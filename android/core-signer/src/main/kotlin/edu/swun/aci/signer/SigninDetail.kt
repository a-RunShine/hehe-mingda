package edu.swun.aci.signer

/** `signin/querySigninDetail` 归一结果（[Invalid] 时调用方须 fail-closed 跳过）。 */
sealed class SigninDetailVerdict {

    abstract val signStatus: Int?

    data object Signed : SigninDetailVerdict() {
        override val signStatus: Int? get() = 1
    }

    data object Unsigned : SigninDetailVerdict() {
        override val signStatus: Int? get() = 0
    }

    data class Invalid(val reason: String) : SigninDetailVerdict() {
        override val signStatus: Int? get() = null

        /** 契约里的枚举名，便于双端对照。 */
        val stateName: String get() = "INVALID"
    }
}

/** 归一已签状态（纯函数，显式拒绝布尔和浮点数以对齐 Python `isinstance(raw, int)`）。 */
object SigninDetail {

    fun normalize(data: Any?, ok: Boolean = true, err: String = ""): SigninDetailVerdict {
        if (!ok) {
            return SigninDetailVerdict.Invalid(err.ifBlank { "querySigninDetail 调用失败" })
        }
        val map = data as? Map<*, *>
            ?: return SigninDetailVerdict.Invalid(
                "querySigninDetail 返回非对象 data：type=" + typeName(data),
            )
        if (map.containsKey("_error")) {
            return SigninDetailVerdict.Invalid(
                map["_error"]?.toString().takeUnless { it.isNullOrBlank() } ?: "querySigninDetail 采集失败",
            )
        }
        val raw = map["signStatus"]
        if (raw is Boolean) {
            return SigninDetailVerdict.Invalid("signStatus 是布尔值（不是整数 1/0）：" + raw)
        }
        if (raw is Int || raw is Long || raw is Short) {
            val value = (raw as Number).toInt()
            return when (value) {
                1 -> SigninDetailVerdict.Signed
                0 -> SigninDetailVerdict.Unsigned
                else -> SigninDetailVerdict.Invalid("signStatus 取值不在 0/1 内：" + value)
            }
        }
        if (raw is Double || raw is Float) {
            return SigninDetailVerdict.Invalid(
                "signStatus 是浮点数（Python 侧 isinstance(int) 为假 -> INVALID）：" + raw,
            )
        }
        if (raw is String) {
            return when (val text = raw.trim()) {
                "1" -> SigninDetailVerdict.Signed
                "0" -> SigninDetailVerdict.Unsigned
                else -> SigninDetailVerdict.Invalid("signStatus 字符串取值不在 0/1 内：'" + text + "'")
            }
        }
        return SigninDetailVerdict.Invalid("signStatus 缺失或形态不认识：" + raw)
    }

    /** 归一结果的契约枚举名（`SIGNED` / `UNSIGNED` / `INVALID`）。 */
    fun stateNameOf(verdict: SigninDetailVerdict): String = when (verdict) {
        SigninDetailVerdict.Signed -> "SIGNED"
        SigninDetailVerdict.Unsigned -> "UNSIGNED"
        is SigninDetailVerdict.Invalid -> "INVALID"
    }

    private fun typeName(value: Any?): String = value?.javaClass?.simpleName ?: "null"
}

/** lesson/queryCurrentLesson 返回里的一条签到活动。 */
data class LessonActivity(
    val activityId: String,
    val isEnd: Boolean?,
    val createTime: String,
)

/** 从 `lesson/queryCurrentLesson` 选出未结束的最新活动（按 `createTime` 取最大）。 */
object CurrentActivitySelector {

    fun select(lessonData: Any?): LessonActivity? {
        val map = lessonData as? Map<*, *> ?: return null
        val list = map["activityList"] as? List<*> ?: return null
        val active = list.mapNotNull { item ->
            val entry = item as? Map<*, *> ?: return@mapNotNull null
            val id = entry["activityId"]?.toString()?.trim().orEmpty()
            if (id.isEmpty()) return@mapNotNull null
            if (isEnded(entry["isEnd"])) return@mapNotNull null
            LessonActivity(
                activityId = id,
                isEnd = entry["isEnd"] as? Boolean,
                createTime = entry["createTime"]?.toString().orEmpty(),
            )
        }
        return active.maxByOrNull { it.createTime }
    }

    private fun isEnded(value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        is String -> value.trim().equals("true", ignoreCase = true)
        else -> false
    }
}
