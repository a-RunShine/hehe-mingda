package edu.swun.aci.signer

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 单个签到活动的执行链：去重 -> checkAllowSign -> detail -> 教室 -> 码 -> 提交 -> 落盘。 */
internal class ActivitySignExecutor(
    private val transport: PageTransport,
    private val stateStore: StateStore,
    private val notifier: Notifier,
    private val clock: Clock,
    private val gate: AlertGate = AlertGate.ALWAYS,
    /**
     * 本轮的服务端展示事实（#296）。探针与 `signin/detail` 在这里顺手写入，
     * 不新增任何请求；没有活动时调用方根本不会走到这里，事实保持 null。
     */
    private val facts: ServerSignFacts = ServerSignFacts(),
    private val config: () -> SignerConfig,
) {

    /** 一次活动执行的结果。 */
    sealed class Result {
        data class Signed(val activityId: String) : Result()
        data class Skipped(val activityId: String, val reason: String) : Result()

        /** 服务端说这个活动已经签过了：跳过，不是失败，也不发告警。 */
        data object AlreadySigned : Result()

        /** 会话/瑞数恢复失败：窗口必须终止。 */
        data class Halted(val step: DutyStep) : Result()

        /** 落盘失败：服务端可能已签，必须立刻停窗口。 */
        data class PersistFailed(val detail: String) : Result()
    }

    /**
     * 执行单个签到活动。
     *
     * [source] 只影响失败事实的来源：用户主动发起的手动测试写成 `MANUAL_TEST`，
     * 永远不进入用户可见查询 / 通知 / 计数（#225）。
     */
    suspend fun execute(
        course: CourseScheduleItem,
        activityId: String,
        week: Int,
        recovery: SessionRecoveryCoordinator,
        source: SignFailureSource = SignFailureSource.AUTO,
    ): Result {
        // 0) jasmc == jasdm 说明上游把教室代码填进名称位，永久拒绝。
        notifier.publishNotifyContext(
            course = course.kcm.takeIf { it.isNotBlank() },
            room = course.jasmc.trim().takeIf { it.isNotEmpty() },
            time = course.kssj.trim().takeIf { it.isNotEmpty() },
            phase = Notifier.PHASE_SIGNING,
        )
        if (isPermanentDataDefect(course)) {
            return skipPermanent(
                activityId = activityId,
                kind = AlertKind.DATA_DEFECT,
                eventKind = "jasmc_jasdm_equal",
                title = "教室名与教室代码相同，已拒绝签到",
                message = "课表数据缺陷：jasmc 与 jasdm 都是 " + course.jasmc +
                    "，教室名不可信。改配置不会好，本轮不再重试这门课（" + course.kcm + "）。",
                deepLink = DeepLinkTarget.Today,
            )
        }

        // 1) checkAllowSign 须在 querySigninDetail 之前发（只读探针，顺序对齐 tools/signer.py）。
        // 返回值只用来给提交失败分类（#222）；探针本身仍然只读、不门禁。
        val allowSignProbe = probeCheckAllowSign(course, activityId, week)
        facts.serverSignStatus = allowSignProbe.signStatus

        // 2) querySigninDetail：去重唯一真值。
        val detailResponse = fetchClassified(
            path = SignerEndpoints.QUERY_SIGNIN_DETAIL,
            method = "POST",
            bodyJson = buildJsonObject { put("activityId", activityId) }.toString(),
            recovery = recovery,
        )
        if (detailResponse is Fetched.Halted) return Result.Halted(detailResponse.step)
        if (detailResponse is Fetched.Failed) {
            // 去重真值拿不到时 fail closed 跳过，避免重复签。
            val recorded = recordFailure(
                course = course,
                activityId = activityId,
                reason = SignFailureReason.UNKNOWN_STATUS,
                detailParts = listOf("query=querySigninDetail", "detail=" + detailResponse.detail),
                source = source,
            )
            return skip(
                activityId = activityId,
                kind = AlertKind.DEDUP_UNKNOWN,
                eventKind = "dedup_unknown",
                title = "无法确认签到状态，已跳过",
                message = "querySigninDetail 未拿到健康响应：" + detailResponse.detail +
                    "。本轮不提交（fail closed）。若持续失败请立即手工签到。",
                deepLink = DeepLinkTarget.Today,
                suppressAlert = recorded,
            )
        }
        val verdict = SigninDetail.normalize(
            JsonPlain.toPlain((detailResponse as Fetched.Ok).response.body?.get("data")),
        )
        when (verdict) {
            is SigninDetailVerdict.Signed -> return rememberServerSigned(course, activityId)
            is SigninDetailVerdict.Invalid -> {
                val recorded = recordFailure(
                    course = course,
                    activityId = activityId,
                    reason = SignFailureReason.UNKNOWN_STATUS,
                    detailParts = listOf("query=querySigninDetail", "detail=" + verdict.reason),
                    source = source,
                )
                return skip(
                    activityId = activityId,
                    kind = AlertKind.DEDUP_UNKNOWN,
                    eventKind = "dedup_unknown",
                    title = "无法确认签到状态，已跳过",
                    message = "querySigninDetail 未能判定签状态，本轮不提交（fail closed）。" +
                        "若持续失败请立即手工签到。原因：" + verdict.reason,
                    deepLink = DeepLinkTarget.Today,
                    suppressAlert = recorded,
                )
            }
            is SigninDetailVerdict.Unsigned -> Unit
        }

        // 3) signin/detail：获取签到方式与剩余秒数。
        val signDetailResponse = fetchClassified(
            path = SignerEndpoints.SIGNIN_DETAIL,
            method = "POST",
            bodyJson = buildJsonObject { put("activityId", activityId) }.toString(),
            recovery = recovery,
        )
        if (signDetailResponse is Fetched.Halted) return Result.Halted(signDetailResponse.step)
        if (signDetailResponse is Fetched.Failed) {
            return skip(
                activityId = activityId,
                kind = AlertKind.DETAIL_UNAVAILABLE,
                eventKind = "signin_detail_failed",
                title = "无法读取签到方式，已跳过",
                message = "signin/detail 未拿到健康响应：" + signDetailResponse.detail +
                    "。本轮不提交，下一轮继续尝试。",
                deepLink = DeepLinkTarget.Today,
            )
        }
        val detailMap = plainObject((signDetailResponse as Fetched.Ok).response.body?.get("data"))
        val detailReadAt = clock.nowEpochMillis()
        val leftSeconds = parseLeftSeconds(detailMap["leftSeconds"])
        // 活动有效期优先取 leftSeconds；这里按读到它的时刻推算绝对时间，后续提交耗时不算进去。
        val leftSecondsExpiresAt = leftSeconds
            ?.takeIf { it > 0 }
            ?.let { detailReadAt + it * 1_000L }
        // #296：活动绝对到期时刻直接取这份已下发的 detail，不为首页另发请求。
        // 存绝对时刻而不是剩余秒：签到成功后事实会跨轮次保留，剩余秒会冻在第一次读到的值。
        facts.activityEndsAtEpochMillis = leftSecondsExpiresAt
        if (leftSeconds != null && leftSeconds <= 0) {
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "activity_expired",
                    "activity=" + activityId.take(16) + " leftSeconds=" + leftSeconds,
                ),
            )
            // 活动已经结束：有效期就是此刻，记录它只为留一条事实，投影不会再展示。
            val recorded = recordFailure(
                course = course,
                activityId = activityId,
                roomName = course.jasmc.trim(),
                reason = SignFailureReason.ACTIVITY_EXPIRED,
                detailParts = listOf("leftSeconds=" + leftSeconds),
                expiresAtOverride = clock.nowEpochMillis(),
                source = source,
            )
            // #225：活动结束是一种收口，不只是「记一条不可见的失败」。
            // 已存在的 OPEN 记录必须落成 EXPIRED，重启后也不会再被当成待处理。
            if (recorded) {
                markExpiredQuietly(activityId)
            }
            return Result.Skipped(
                activityId,
                RedactedSummary.scrub("活动已过期（leftSeconds=" + leftSeconds + "），未提交"),
            )
        }
        val signType = detailMap["signinType"]?.toString()
        val methodLabel = SignMethodText.label(signType)
        val allowedLabel = SignMethodText.allowed(config().acceptTypes)
        if (methodLabel.isNotBlank()) {
            notifier.publishNotifyContext(
                course = course.kcm.takeIf { it.isNotBlank() },
                room = course.jasmc.trim().takeIf { it.isNotEmpty() },
                time = course.kssj.trim().takeIf { it.isNotEmpty() },
                method = methodLabel,
                allowed = allowedLabel,
                phase = Notifier.PHASE_SIGNING,
            )
        }
        if (!config().accepts(signType)) {
            val recorded = recordFailure(
                course = course,
                activityId = activityId,
                roomName = course.jasmc.trim(),
                reason = SignFailureReason.UNSUPPORTED_SIGN_TYPE,
                detailParts = listOf(
                    "signinType=" + signType,
                    "allowed=" + config().acceptTypes.sorted().joinToString(","),
                ),
                leftSecondsExpiresAt = leftSecondsExpiresAt,
                source = source,
            )
            return skipPermanent(
                activityId = activityId,
                kind = AlertKind.UNSUPPORTED_SIGN_TYPE,
                eventKind = "unsupported_sign_type",
                title = "未启用的签到方式，已跳过",
                message = "签到方式 " + signType + " 不在白名单 " + config().acceptTypes.sorted() +
                    " 内，已跳过活动 " + activityId.take(16) + "（" + course.kcm + "）。请手动签到。",
                deepLink = DeepLinkTarget.Settings("advanced"),
                suppressAlert = recorded,
            )
        }

        // 4) 位置判定：只读唯一判定值 RoomVerdict（#205），六个来源/拒签分支留在 RoomRegistry 内部。
        val registry = config().roomRegistry()
        val allowFallback = config().fallback.enabled && config().allowFallback
        val roomVerdict = registry.verdict(course.jasmc, allowFallback = allowFallback)
        if (!roomVerdict.canSign) {
            when (roomVerdict.rejectReason) {
                RoomRejectReason.UNCONFIRMED_LEGACY -> {
                    val where = roomVerdict.buildingName?.let { "（按前缀推测在" + it + "）" }.orEmpty()
                    notifier.publishNotifyContext(
                        course = course.kcm.takeIf { it.isNotBlank() },
                        room = roomVerdict.displayName.takeIf { it.isNotBlank() },
                        time = course.kssj.trim().takeIf { it.isNotEmpty() },
                    )
                    val recorded = recordRoomFailure(
                        course = course,
                        activityId = activityId,
                        verdict = roomVerdict,
                        reason = SignFailureReason.UNCONFIGURED_ROOM,
                        leftSecondsExpiresAt = leftSecondsExpiresAt,
                        source = source,
                    )
                    return skipPermanent(
                        activityId = activityId,
                        kind = AlertKind.UNCONFIGURED_ROOM,
                        eventKind = "room_unconfirmed",
                        title = "地点还没有手动绑定，已拒绝签到",
                        message = "地点 " + roomVerdict.displayName + where +
                            "还没有手动绑定，已拒绝签到。请到「教学楼位置」地图选点。",
                        deepLink = DeepLinkTarget.RoomPicker(roomVerdict.displayName),
                        suppressAlert = recorded,
                    )
                }
                RoomRejectReason.PENDING_ROOM -> {
                    val recorded = recordRoomFailure(
                        course = course,
                        activityId = activityId,
                        verdict = roomVerdict,
                        reason = SignFailureReason.UNCONFIGURED_ROOM,
                        leftSecondsExpiresAt = leftSecondsExpiresAt,
                        source = source,
                    )
                    return skipPermanent(
                        activityId = activityId,
                        kind = AlertKind.UNCONFIGURED_ROOM,
                        eventKind = "fallback_blocked",
                        title = "地点未匹配，已拒绝签到",
                        message = "地点 " + roomVerdict.displayName + "（" + roomVerdict.rawLocation +
                            "）还没有手动绑定，已拒绝签到。请到「教学楼位置」地图选点。",
                        deepLink = DeepLinkTarget.RoomPicker(roomVerdict.displayName),
                        suppressAlert = recorded,
                    )
                }
                RoomRejectReason.UNMATCHED -> {
                    // 空白地点没有可跳转的地点名。
                    val pendingName = roomVerdict.rawLocation.ifEmpty { null }
                    val deepLink = pendingName
                        ?.let { DeepLinkTarget.RoomPicker(it) }
                        ?: DeepLinkTarget.Today
                    notifier.publishNotifyContext(
                        course = course.kcm.takeIf { it.isNotBlank() },
                        room = (pendingName ?: course.jasmc).trim().takeIf { it.isNotEmpty() },
                        time = course.kssj.trim().takeIf { it.isNotEmpty() },
                    )
                    val recorded = recordRoomFailure(
                        course = course,
                        activityId = activityId,
                        verdict = roomVerdict,
                        reason = SignFailureReason.UNCONFIGURED_ROOM,
                        leftSecondsExpiresAt = leftSecondsExpiresAt,
                        source = source,
                    )
                    return skipPermanent(
                        activityId = activityId,
                        kind = AlertKind.UNCONFIGURED_ROOM,
                        eventKind = "fallback_blocked",
                        title = "地点未匹配，已拒绝签到",
                        message = "地点 " + course.jasmc.trim() +
                            " 还未匹配，已拒绝签到。请到「教学楼位置」地图选点。" +
                            "已登记地点：" + registry.rooms.joinToString("、") { it.jasmc } + "。",
                        deepLink = deepLink,
                        suppressAlert = recorded,
                    )
                }
                null -> error("canSign=false 却没有拒签原因：" + roomVerdict)
            }
        }

        val coords = requireNotNull(roomVerdict.coords) { "可签判定必须带坐标：" + roomVerdict }
        val roomLabel = when (roomVerdict.source) {
            // 已知楼栋默认直签（#152 / #158）：坐标是楼栋提交点（地图原始点，明德楼用实签点）。
            // 内置 15 栋不能再微调到单间；事件里仍写「楼栋估算」，好跟历史记录对齐。
            RoomVerdictSource.BUILDING_PREFIX -> {
                warnBuildingEstimate(roomVerdict)
                roomVerdict.displayName
            }
            RoomVerdictSource.BUILT_IN_OVERRIDE -> roomVerdict.displayName
            RoomVerdictSource.MANUAL_BINDING -> {
                if (!roomVerdict.verified) {
                    warnUnverifiedRoom(roomVerdict, activityId)
                }
                roomVerdict.displayName
            }
            RoomVerdictSource.FALLBACK -> {
                warnFallbackCoords(course, activityId, coords)
                "fallback"
            }
            // 可签时不可能走到这里；保留显式分支，新增来源时编译期就红。
            RoomVerdictSource.ROOM_TABLE, RoomVerdictSource.UNMATCHED ->
                error("可签判定不应来自 " + roomVerdict.source)
        }

        // 5) 签到码。
        val code = SignCodeResolver.resolve(
            signinType = signType,
            detail = detailMap,
            activityId = activityId,
            epochSeconds = clock.nowEpochMillis() / 1000,
        )
        if ((signType ?: "").trim().uppercase() == "NUMBER") {
            // 仅记录码来源（不记录码值本身），用于排查 TOTP/numcode 路径。
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(
                    clock.nowEpochMillis(),
                    "sign_code_source",
                    "NUMBER 码来源=" + code.source.name + " activity=" + activityId.take(16),
                ),
            )
        }
        if (code.code.isEmpty() && !code.isCodeExpectedEmpty) {
            val recorded = recordFailure(
                course = course,
                activityId = activityId,
                roomName = course.jasmc.trim(),
                reason = SignFailureReason.UNSUPPORTED_SIGN_TYPE,
                detailParts = listOf("sign_code_missing", "source=" + code.source.name),
                leftSecondsExpiresAt = leftSecondsExpiresAt,
                source = source,
            )
            return skip(
                activityId = activityId,
                kind = AlertKind.UNSUPPORTED_SIGN_TYPE,
                eventKind = "sign_code_missing",
                title = "签到码为空，已拒绝提交",
                message = "签到方式 " + signType + " 需要非空 code，但 detail 里既没有种子也没有静态码" +
                    "（来源 " + code.source.name + "）。已跳过活动 " + activityId.take(16) +
                    "（" + course.kcm + "），请手动签到。",
                deepLink = DeepLinkTarget.Settings("advanced"),
                suppressAlert = recorded,
            )
        }

        // 6) 提交（只对传输层失败重试）。
        val payload = SignRequestBuilder.build(
            activityId = activityId,
            code = code.code,
            coords = coords,
            deviceId = stateStore.getOrCreateDeviceId(),
        )
        val body = buildJsonObject {
            for ((key, value) in payload) {
                when (value) {
                    is Int -> put(key, value)
                    is Double -> put(key, value)
                    else -> put(key, value.toString())
                }
            }
        }.toString()

        val submission = submitWithRetry(body, recovery)
        if (submission is Fetched.Halted) return Result.Halted(submission.step)
        // #220 第 1 节：弱网 / 瑞数恢复后没有补发，只写原日事件并 Skipped，
        // 不写失败事实（否则会弹出「教务没说原因」，下一秒补签成功又自动收口）。
        if (submission is Fetched.NoConclusion) {
            val reason = "提交无业务结论（status=" + submission.response.status + " code=null）"
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "sign_failed", RedactedSummary.scrub(reason)),
            )
            return Result.Skipped(activityId, RedactedSummary.scrub(reason))
        }
        val signResponse = (submission as Fetched.Ok).response
        val signCode = signResponse.body?.let { ScheduleJson.intField(it, "code") }
        // 兜底：传输失败（-1）永远不是「教务拒绝」，不得写成失败事实。
        if (signResponse.status == PageTransport.TRANSPORT_FAILURE_STATUS) {
            val reason = "提交传输失败（status=" + signResponse.status + "）"
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "sign_failed", RedactedSummary.scrub(reason)),
            )
            return Result.Skipped(activityId, RedactedSummary.scrub(reason))
        }
        if (signResponse.status != 200 || signCode != 200) {
            val reason = "提交未成功（status=" + signResponse.status + " code=" + signCode + "）"
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "sign_failed", RedactedSummary.scrub(reason)),
            )
            // #222 / #223：提交被拒时写一条需要用户处理的事实。探针明确 NOT_IN_SCOPE 才算
            // 位置失败；拿不到明确状态就落到「教务没说明原因」，不猜。记录失败不改变控制流。
            val detailParts = mutableListOf("status=" + signResponse.status, "code=" + signCode)
            allowSignProbe.serverStatus?.let { detailParts += "allow=" + it }
            recordFailure(
                course = course,
                activityId = activityId,
                roomName = roomVerdict.displayName,
                reason = if (allowSignProbe.isOutOfScope) {
                    SignFailureReason.OUT_OF_SCOPE
                } else {
                    SignFailureReason.UNKNOWN_SERVER_REASON
                },
                detailParts = detailParts,
                leftSecondsExpiresAt = leftSecondsExpiresAt,
                source = source,
            )
            return Result.Skipped(activityId, RedactedSummary.scrub(reason))
        }

        // 7) 先落盘再通知：通知发出去了而状态没记住，下一轮会对同一个活动再提交一次。
        val record = SignRecord(
            activityId = activityId,
            signedAtEpochMillis = clock.nowEpochMillis(),
            courseName = course.kcm,
            signType = (signType ?: "").trim().uppercase(),
            roomName = roomLabel,
        )
        try {
            stateStore.markActivitySigned(record)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val detailText = RedactedSummary.scrub(
                "已签状态落盘失败，本轮中止（服务端可能已签到成功）：" + error.message,
            )
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "persist_failed", detailText),
            )
            notifier.postHighPriorityAlert(
                kind = AlertKind.PERSIST_FAILED,
                title = "已签状态未能保存",
                body = RedactedSummary.scrub(
                    detailText + " 值守已紧急中止，请在应用内确认考勤状态后再继续。",
                ),
                deepLink = DeepLinkTarget.Today,
            )
            return Result.PersistFailed(detailText)
        }
        // #225：这次真的签上了，之前同一活动的失败事实必须收口，红卡 / 列表 / 通知一起消失。
        resolveFailureQuietly(activityId)
        // 「签上后通知我」关掉只压掉这条成功通知；日志与账本照写，异常告警照发。
        if (config().notifyOnResult) {
            val method = SignMethodText.label(record.signType)
            val methodPhrase = if (method.isBlank()) "签到成功" else method + "签到成功"
            notifier.postHighPriorityAlert(
                kind = AlertKind.SIGN_SUCCESS,
                title = "签到成功",
                body = RedactedSummary.scrub(
                    course.kcm + " · 教室 " + record.roomName + " · " + methodPhrase,
                ),
                deepLink = DeepLinkTarget.Today,
            )
        }
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(
                clock.nowEpochMillis(),
                "signed",
                RedactedSummary.scrub(course.kcm + " " + activityId.take(16)),
            ),
        )
        return Result.Signed(activityId)
    }

    // 传输前置管道

    /** 带恢复前置的请求结果（[Failed] 区分传输/服务端故障与业务拒绝）。 */
    private sealed class Fetched {
        class Ok(val response: RawProbeResponse) : Fetched()
        class Halted(val step: DutyStep) : Fetched()
        class Failed(val detail: String) : Fetched()

        /**
         * 恢复链成功，但这次提交没有拿到任何业务结论（传输失败 / 瑞数恢复后未补发）。
         *
         * #220 第 1 节把弱网与瑞数排除在「签到失败」之外：这类结果只能写日事件并
         * `Skipped`，不能变成一张「教务没说原因」的失败卡。
         */
        class NoConclusion(val response: RawProbeResponse) : Fetched()
    }

    /** 统一传输前置：处理二次导航、健康分类并按需走恢复链。 */
    private suspend fun fetchClassified(
        path: String,
        method: String,
        bodyJson: String?,
        recovery: SessionRecoveryCoordinator,
        requireUser: Boolean = false,
    ): Fetched {
        var refetched = 0
        while (true) {
            var response = transport.fetch(path, method, bodyJson)
            if (response.redirected && refetched == 0) {
                // 二次导航重载后重问，不计入弱网。
                if (!transport.reloadJwcIndex()) return Fetched.Halted(DutyStep.RushiBlocked)
                response = transport.fetch(path, method, bodyJson)
            }
            val health = ProbeClassifier.classify(response.toProbeResponse(requireUser = requireUser))
            if (health.state == HealthState.OK) return Fetched.Ok(response)
            when (val outcome = recovery.recover(health)) {
                is SessionRecoveryCoordinator.Outcome.Halted -> return Fetched.Halted(outcome.step)
                is SessionRecoveryCoordinator.Outcome.Recovered -> {
                    refetched += 1
                    if (refetched > 1) {
                        return Fetched.Failed(
                            "恢复后仍无健康响应（" + health.detail + "）",
                        )
                    }
                }
            }
        }
    }

    /** 提交签到请求：仅对非业务响应按 [SignerConfig.maxSignRetries] 重试（循环内不等待、不做恢复，用尽后走一次恢复但不补发）。 */
    private suspend fun submitWithRetry(
        bodyJson: String,
        recovery: SessionRecoveryCoordinator,
    ): Fetched {
        val baseAttempts = config().maxSignRetries.coerceAtLeast(0) + 1
        var attemptsAllowed = baseAttempts
        var attempt = 0
        var last: RawProbeResponse? = null
        while (attempt < attemptsAllowed) {
            attempt += 1
            val response = transport.fetch(SignerEndpoints.SIGN, "POST", bodyJson)
            last = response
            if (response.redirected) {
                if (!transport.reloadJwcIndex()) return Fetched.Halted(DutyStep.RushiBlocked)
                continue
            }
            if (hasBusinessConclusion(response)) {
                if (isSessionExpiredBusinessResponse(response)) {
                    // HTTP 200 + code=401：会话已失效，不是普通业务拒签。
                    // 走会话失效恢复链；恢复成功允许补发一次提交。
                    val health = ProbeClassifier.classify(response.toProbeResponse())
                    when (val outcome = recovery.recover(health)) {
                        is SessionRecoveryCoordinator.Outcome.Halted ->
                            return Fetched.Halted(outcome.step)
                        is SessionRecoveryCoordinator.Outcome.Recovered -> {
                            if (attemptsAllowed < baseAttempts + 1) attemptsAllowed = baseAttempts + 1
                            continue
                        }
                    }
                }
                return Fetched.Ok(response)
            }
        }
        val finalResponse = last ?: RawProbeResponse(PageTransport.TRANSPORT_FAILURE_STATUS, null)
        // 重试用尽仍没有业务结论（传输失败 / 非业务响应）：恢复只负责把会话救回来，
        // 不补发提交，所以即使恢复成功也不能把这条失败响应当成「提交被拒」。
        val health = ProbeClassifier.classify(finalResponse.toProbeResponse())
        if (health.state == HealthState.OK) return Fetched.NoConclusion(finalResponse)
        return when (val outcome = recovery.recover(health)) {
            is SessionRecoveryCoordinator.Outcome.Recovered -> Fetched.NoConclusion(finalResponse)
            is SessionRecoveryCoordinator.Outcome.Halted -> Fetched.Halted(outcome.step)
        }
    }

    /** HTTP 200 + 业务码 401/403 表示业务会话失效，必须走会话恢复链。 */
    private fun isSessionExpiredBusinessResponse(response: RawProbeResponse): Boolean {
        if (response.status != 200) return false
        val code = response.body?.let { ScheduleJson.intField(it, "code") } ?: return false
        return code == 401 || code == 403
    }

    /** 响应为 HTTP 200 且 JSON 含非 null 的 `code` 字段时视为拿到业务结论。 */
    private fun hasBusinessConclusion(response: RawProbeResponse): Boolean {
        if (response.status != 200) return false
        val body = response.body ?: return false
        val code = body["code"] ?: return false
        return code !is kotlinx.serialization.json.JsonNull
    }

    // 辅助

    /**
     * checkAllowSign 探针（只读、不门禁），结论进日事件并作为返回值交给调用点。
     *
     * 返回值只用于后续把提交失败分成「位置不在范围」与「教务没说明原因」；
     * 本函数不改变提交顺序、不参与门禁、不写已签记录。
     */
    internal suspend fun probeCheckAllowSign(
        course: CourseScheduleItem,
        activityId: String,
        week: Int,
    ): CheckAllowSignProbe {
        val registry = config().roomRegistry()
        val allowFallback = config().fallback.enabled && config().allowFallback
        // 探针与真实提交读同一份判定（#205）：可签才带坐标，不再各写一遍分支。
        val roomVerdict = registry.verdict(course.jasmc, allowFallback = allowFallback)
        val coords = roomVerdict.coords.takeIf { roomVerdict.canSign }
        val query = SignRequestBuilder.checkAllowSignQuery(
            course = course,
            week = week,
            coords = coords,
            activityId = activityId,
        )
        val response = transport.fetch(query, "GET")
        val probe = CheckAllowSignProbe.from(response)
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(
                clock.nowEpochMillis(),
                "check_allow_sign",
                RedactedSummary.scrub(
                    "activity=" + activityId.take(16) + " http=" + response.status +
                        " status=" + probe.serverStatus,
                ),
            ),
        )
        return probe
    }

    /**
     * 服务端说这个活动已经签过：记进本地已签，下一轮不再提交。
     * 落盘失败按「服务端可能已签、本地没记住」中止，不把它当成没签上。
     */
    private suspend fun rememberServerSigned(course: CourseScheduleItem, activityId: String): Result {
        val record = SignRecord(
            activityId = activityId,
            signedAtEpochMillis = clock.nowEpochMillis(),
            courseName = course.kcm,
            signType = "SERVER",
            roomName = course.jasmc.trim(),
        )
        try {
            stateStore.markActivitySigned(record)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val detailText = RedactedSummary.scrub(
                "服务端已签，但本地没记住（" + error.message + "）。本轮中止，避免收口时把它当成没签上。",
            )
            safeAppendDailyEvent(
                stateStore,
                DailyEvent(clock.nowEpochMillis(), "persist_failed", detailText),
            )
            notifier.postHighPriorityAlert(
                kind = AlertKind.PERSIST_FAILED,
                title = "已签状态未能保存",
                body = detailText,
                deepLink = DeepLinkTarget.Today,
            )
            return Result.PersistFailed(detailText)
        }
        // #225：服务端判定已签同样是补签成功，失败事实按同一规则收口。
        resolveFailureQuietly(activityId)
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(
                clock.nowEpochMillis(),
                "server_already_signed",
                RedactedSummary.scrub("activity=" + activityId.take(16) + " 服务端已签，未再提交"),
            ),
        )
        return Result.AlreadySigned
    }

    /** 记录未实测坐标告警（事件每轮记，横幅按教室去重）。 */
    private suspend fun warnUnverifiedRoom(verdict: RoomVerdict, activityId: String) {
        val coords = requireNotNull(verdict.coords)
        val message = "教室 " + verdict.displayName + " 的坐标未经实测（verified=false），本次用 " +
            coords.latitude + "," + coords.longitude + " (accuracy=" + coords.accuracy + ") 提交。"
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(clock.nowEpochMillis(), "room_unverified", RedactedSummary.scrub(message)),
        )
        if (gate.shouldAlert(verdict.displayName, "room_unverified")) {
            notifier.postHighPriorityAlert(
                kind = AlertKind.COORD_WARNING,
                title = "使用了未实测的教室坐标",
                body = RedactedSummary.scrub(message + " 活动 " + activityId.take(16) + "。"),
                deepLink = DeepLinkTarget.Settings("rooms"),
            )
        }
    }

    /** 记录「用的是楼栋估算坐标」事件（每轮记一条，不弹横幅：这是正常路径，不是异常）。 */
    private suspend fun warnBuildingEstimate(verdict: RoomVerdict) {
        val coords = requireNotNull(verdict.coords)
        val message = "教室 " + verdict.displayName + " 走楼栋估算（" + verdict.buildingName.orEmpty() +
            "），本次用 " + coords.latitude + "," + coords.longitude +
            " (accuracy=" + coords.accuracy + ") 提交。"
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(clock.nowEpochMillis(), "room_building_estimate", RedactedSummary.scrub(message)),
        )
    }

    /** 记录兜底坐标告警（事件每轮记，横幅按教室去重）。 */
    private suspend fun warnFallbackCoords(
        course: CourseScheduleItem,
        activityId: String,
        coords: SignCoordinates,
    ) {
        val message = "教室 " + course.jasmc + " 未命中任何教室，本次使用兜底坐标 " +
            coords.latitude + "," + coords.longitude + " (accuracy=" + coords.accuracy + ") 提交。"
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(clock.nowEpochMillis(), "fallback_used", RedactedSummary.scrub(message)),
        )
        if (gate.shouldAlert(course.jasmc.ifBlank { "fallback" }, "fallback_used")) {
            notifier.postHighPriorityAlert(
                kind = AlertKind.COORD_WARNING,
                title = "使用了兜底坐标",
                body = RedactedSummary.scrub(message + " 活动 " + activityId.take(16) + "。"),
                deepLink = DeepLinkTarget.Settings("rooms"),
            )
        }
    }

    /** 记录一条「永久性缺陷」的日事件 + 高优告警，并返回 Skipped。 */
    private suspend fun skipPermanent(
        activityId: String,
        kind: AlertKind,
        eventKind: String,
        title: String,
        message: String,
        deepLink: DeepLinkTarget?,
        suppressAlert: Boolean = false,
    ): Result = recordSkip(activityId, kind, eventKind, title, message, deepLink, suppressAlert)

    /** 记录一条可重试的跳过（只记事件 + 告警，不阻断后续轮次）。 */
    private suspend fun skip(
        activityId: String,
        kind: AlertKind,
        eventKind: String,
        title: String,
        message: String,
        deepLink: DeepLinkTarget?,
        suppressAlert: Boolean = false,
    ): Result = recordSkip(activityId, kind, eventKind, title, message, deepLink, suppressAlert)

    /**
     * 写入跳过日事件并按 `(activityId, eventKind)` 去重发送告警。
     *
     * [suppressAlert] 为 true 表示这次失败已经写成六类失败事实、由日级合并通知承载（#224），
     * 不再单独发一条旧的高优告警 —— 同一次失败收到两条通知，用户会以为发生了两次。
     * 日事件仍然照写：它是记录日志与排查的证据，和「打扰用户」无关。
     */
    private suspend fun recordSkip(
        activityId: String,
        kind: AlertKind,
        eventKind: String,
        title: String,
        message: String,
        deepLink: DeepLinkTarget?,
        suppressAlert: Boolean,
    ): Result {
        val scrubbed = RedactedSummary.scrub(message)
        safeAppendDailyEvent(
            stateStore,
            DailyEvent(clock.nowEpochMillis(), eventKind, scrubbed),
        )
        if (!suppressAlert && gate.shouldAlert(activityId, eventKind)) {
            notifier.postHighPriorityAlert(kind = kind, title = title, body = scrubbed, deepLink = deepLink)
        }
        return Result.Skipped(activityId, scrubbed)
    }

    private fun isPermanentDataDefect(course: CourseScheduleItem): Boolean {
        val location = course.jasmc.trim()
        val code = course.jasdm?.trim().orEmpty()
        return location.isNotEmpty() && code.isNotEmpty() && location == code
    }

    /**
     * 记录一条需要用户处理的签到失败事实（#222 / #223 的六类原因共用这一个接缝）。
     *
     * 有效期优先用 `signin/detail` 的 `leftSeconds` 推算；拿不到时用这节课**可签时段**的
     * 结束时间兜底，并在 [SignFailure.detail] 里注明「按可签时段估算」，避免把估算值说成精确值。
     * 两个来源都拿不到时不写：一条没有有效期的事实永远无法收口，也不该被投影出来。
     * [expiresAtOverride] 给「活动已经结束」这类已知终点用，不再套兜底估算。
     *
     * [roomName] 为空时用课表上的地点原文；[detailParts] 必须是已脱敏的技术信息，
     * 不含姓名、学号、会话凭据或设备标识。
     *
     * 写失败（磁盘满 / 状态损坏）在这里吞掉：记录失败是展示层的事实，不能反过来改变
     * 签到控制流 —— 该继续轮询的继续轮询，该跳过的仍按原逻辑跳过。
     *
     * 返回是否**真的写成了一条事实**。调用方据此决定要不要压掉旧的 `AlertKind` 告警：
     * 没写成（有效期取不到 / 磁盘写失败）时仍保留旧告警，否则同一次失败会一条提醒都没有。
     */
    private suspend fun recordFailure(
        course: CourseScheduleItem,
        activityId: String,
        reason: SignFailureReason,
        detailParts: List<String>,
        roomName: String = "",
        leftSecondsExpiresAt: Long? = null,
        expiresAtOverride: Long? = null,
        source: SignFailureSource = SignFailureSource.AUTO,
    ): Boolean {
        val now = clock.nowEpochMillis()
        val nowLocal = clock.currentLocalDateTime()
        val fallbackExpiresAt = CourseSchedulePlanner
            .computeWindow(course, nowLocal, config().windowPolicy())
            ?.stop
            ?.let { stop -> now + java.time.Duration.between(nowLocal, stop).toMillis() }
        val expiresAt = expiresAtOverride ?: leftSecondsExpiresAt ?: fallbackExpiresAt ?: return false

        val detail = detailParts.toMutableList()
        if (expiresAtOverride == null && leftSecondsExpiresAt == null && fallbackExpiresAt != null) {
            detail += "expires=按签到时间估算"
        }

        var recorded = false
        try {
            stateStore.recordSignFailure(
                SignFailure(
                    activityId = activityId,
                    courseName = course.kcm,
                    roomName = roomName.ifBlank { course.jasmc.trim() },
                    courseTime = courseTimeText(course),
                    occurredAtEpochMillis = now,
                    expiresAtEpochMillis = expiresAt,
                    reason = reason,
                    detail = RedactedSummary.scrub(detail.joinToString(" ")),
                    source = source,
                ),
            )
            recorded = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 见方法注释：写不进展示事实不影响本轮签到控制流。
        }
        if (!recorded) return false
        // 失败事实落盘后立刻刷新合并通知（#224）。通知只是展示层：读失败或发失败
        // 都不能反过来影响签到控制流，所以整段再吞一次异常。
        refreshFailureNotification()
        return true
    }

    /** 教室拒绝的三条分支共用：地点没绑定 / 兜底被禁 / 待配，都归 [SignFailureReason.UNCONFIGURED_ROOM]。 */
    private suspend fun recordRoomFailure(
        course: CourseScheduleItem,
        activityId: String,
        verdict: RoomVerdict,
        reason: SignFailureReason,
        leftSecondsExpiresAt: Long?,
        source: SignFailureSource,
    ): Boolean {
        val detailParts = mutableListOf("room=" + (verdict.rejectReason?.name ?: "UNKNOWN"))
        verdict.rawLocation.takeIf { it.isNotBlank() }?.let { detailParts += "raw=" + it }
        return recordFailure(
            course = course,
            activityId = activityId,
            roomName = verdict.displayName,
            reason = reason,
            detailParts = detailParts,
            leftSecondsExpiresAt = leftSecondsExpiresAt,
            source = source,
        )
    }

    /**
     * 补签成功收口（#225）：把该活动的失败标成 `RESOLVED` 并刷新通知。
     *
     * 收口写失败不回滚已经成功的签到：签到结果已经落盘，失败提醒只是展示层。
     * 下一次成功 / 前台重读仍会再试。
     */
    private suspend fun resolveFailureQuietly(activityId: String) {
        try {
            stateStore.markSignFailureResolved(activityId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        refreshFailureNotification()
    }

    /** 活动到期收口（#225）：标记 `EXPIRED`，让重启后的读取也不会再把它当成待处理。 */
    private suspend fun markExpiredQuietly(activityId: String) {
        try {
            stateStore.markSignFailureExpired(activityId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        refreshFailureNotification()
    }

    /** 重读今天可见的失败并交给通知层；展示层失败不影响签到控制流。 */
    private suspend fun refreshFailureNotification() {
        try {
            val notifyNow = clock.nowEpochMillis()
            val visible = stateStore.loadSignFailures(
                clock.currentLocalDateTime().toLocalDate(),
                notifyNow,
            )
            notifier.updateSignFailureNotification(visible, notifyNow)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 通知刷新失败不影响本轮签到。
        }
    }

    /** 课程时间展示文本；起止缺一时用能拿到的一半，不硬拼分隔符。 */
    private fun courseTimeText(course: CourseScheduleItem): String {
        val start = course.kssj.trim()
        val end = course.jssj.trim()
        return when {
            start.isNotEmpty() && end.isNotEmpty() -> start + "-" + end
            else -> start.ifEmpty { end }
        }
    }

    /** `leftSeconds` 的宽松整形：服务端给 "600" / 600 / 600.0 都见过。 */
    private fun parseLeftSeconds(value: Any?): Int? {
        if (value == null || value is Boolean) return null
        val text = value.toString().trim()
        if (text.isEmpty()) return null
        text.toIntOrNull()?.let { return it }
        val asDouble = text.toDoubleOrNull() ?: return null
        if (!asDouble.isFinite()) return null
        return asDouble.toInt()
    }

    private fun plainObject(element: kotlinx.serialization.json.JsonElement?): Map<String, Any?> {
        val map = JsonPlain.toPlain(element) as? Map<*, *> ?: return emptyMap()
        return map.entries.associate { (key, value) -> key.toString() to value }
    }

}
