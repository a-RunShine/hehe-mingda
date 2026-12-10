package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.ui.app.guide.GuideStep
import edu.swun.aci.app.ui.app.guide.guideAnchor

/**
 * 「我的」：身份条 + 三组功能卡 + 底部版本行，照 0.2.0 原型的值右置版
 * （`docs/prototype-0.2.0/index.html` 的 `.mehead` / `.label` / `.card` / `.row`）。
 *
 * 每行只有一段话：左边标题、右边状态值、行尾箭头。没有图标块、没有副标题，
 * 状态藏在第二行的问题就没了，整页也因此一屏能看完三组。
 *
 * 「写什么字、用什么颜色」全部由 [MeRowProjector] 决定，这里只负责画。
 */
@Composable
fun MeScreen(
    username: String,
    studentName: String,
    studentClass: String,
    syncing: Boolean,
    lastSyncText: String,
    termName: String,
    maxWeek: Int,
    versionName: String,
    buildDate: String,
    dutyEnabled: Boolean,
    permGranted: Int,
    rooms: MeRoomsFact,
    widgetCount: Int,
    appearance: Appearance = Appearance.SYSTEM,
    onAccount: () -> Unit,
    /** 重开登录全屏页关闭后，焦点回到这一行。 */
    accountFocus: FocusRequester? = null,
    onOpenGuard: () -> Unit,
    onOpenPerms: () -> Unit,
    onOpenSim: () -> Unit,
    onOpenRooms: () -> Unit,
    onOpenSemesterInsight: () -> Unit,
    onOpenTConfig: () -> Unit,
    onOpenLog: () -> Unit,
    onOpenWidgets: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenAbout: () -> Unit,
    /** 取件码原型入口：只有 debuggable 包为 true，release 包不出现这一行。 */
    pickupCodeEntryVisible: Boolean = false,
    onOpenPickupCode: () -> Unit = {},
) {
    val facts = MeFacts(
        syncing = syncing,
        dutyEnabled = dutyEnabled,
        permGranted = permGranted,
        rooms = rooms,
        lastSyncText = lastSyncText,
        maxWeek = maxWeek,
        widgetCount = widgetCount,
        appearance = appearance,
    )
    val projection = remember(facts) { MeRowProjector.project(facts) }
    fun row(id: MeRowId): MeRow = projection.rows.first { it.id == id }

    // 身份位：原型是「姓名 + 学号 · 班级」，姓名取不到才退回学号当主行。
    val identityName = studentName.ifBlank { username }
    val identityInitial = if (studentName.isNotBlank()) studentName.take(1) else "我"
    val identitySub = when {
        syncing -> "正在同步教务数据…"
        // 有姓名时：主行姓名，副行「学号 · 班级」（原型 .m2 就是这两段）
        studentName.isNotBlank() -> listOfNotNull(
            username.takeIf { it.isNotBlank() },
            studentClass.takeIf { it.isNotBlank() },
        ).joinToString(" · ").ifBlank { "${termName.ifBlank { "本学期" }} · 凭据已加密保存" }
        // 没有姓名时：主行已经是学号了，副行退成班级 / 学期
        else -> studentClass.ifBlank { "${termName.ifBlank { "本学期" }} · 凭据已加密保存" }
    }

    Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            // ---- .mehead ----
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(54.dp).clip(CircleShape).background(AppColors.Sel),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(identityInitial, color = AppColors.Ink, fontSize = 20.sp, fontWeight = FontWeight(600))
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        identityName,
                        color = AppColors.Ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight(650),
                        letterSpacing = (-0.27).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        identitySub,
                        color = AppColors.Ink3,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                ConnPill(projection.connection)
            }

            // ---- 值守 ----
            MeLabel("值守")
            MeGroup {
                MeRow(
                    row(MeRowId.DUTY),
                    divider = false,
                    // 功能引导第 4 步：入口行与值守二级页的总开关都挂同一个锚点，
                    // 二级页打开时后者压过这里。
                    modifier = Modifier.guideAnchor(GuideStep.DUTY.id),
                    onClick = onOpenGuard,
                )
                MeRow(
                    row(MeRowId.PERMS),
                    divider = true,
                    // 功能引导第 3 步：只挂锚点，引导自己决定何时把用户带到这里。
                    modifier = Modifier.guideAnchor(GuideStep.PERMISSIONS.id),
                    onClick = onOpenPerms,
                )
                MeRow(row(MeRowId.SIM), divider = true, onClick = onOpenSim)
                MeRow(
                    row(MeRowId.ROOMS),
                    divider = true,
                    // 功能引导第 2 步：只挂锚点，引导自己决定何时把用户带到这里。
                    modifier = Modifier.guideAnchor(GuideStep.LOCATION.id),
                    onClick = onOpenRooms,
                )
            }

            // ---- 数据 ----
            MeLabel("数据")
            MeGroup {
                MeRow(
                    row(MeRowId.ACCOUNT),
                    divider = false,
                    focusRequester = accountFocus,
                    onClick = onAccount,
                )
                MeRow(row(MeRowId.TIMETABLE), divider = true, onClick = onOpenTConfig)
                MeRow(row(MeRowId.SEMESTER_INSIGHT), divider = true, onClick = onOpenSemesterInsight)
                MeRow(row(MeRowId.LOG), divider = true, onClick = onOpenLog)
                MeRow(row(MeRowId.WIDGETS), divider = true, onClick = onOpenWidgets)
            }

            // ---- 其他 ----
            MeLabel("其他")
            MeGroup {
                if (pickupCodeEntryVisible) {
                    MeRow(
                        MeRow(
                            id = MeRowId.PICKUP,
                            title = MeRowId.PICKUP.title,
                            value = MeRowValue("仅调试包", MeValueTone.NORMAL),
                        ),
                        divider = false,
                        onClick = onOpenPickupCode,
                    )
                    MeRow(row(MeRowId.APPEARANCE), divider = true, onClick = onOpenAppearance)
                } else {
                    MeRow(row(MeRowId.APPEARANCE), divider = false, onClick = onOpenAppearance)
                }
                MeRow(row(MeRowId.ABOUT), divider = true, onClick = onOpenAbout)
            }

            // ---- .ver ----
            Text(
                "${AppIdentity.DISPLAY_NAME} v$versionName · $buildDate",
                color = AppColors.Ink5,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            )
            // 系统导航条 + 100dp，版本行滚到底时仍在悬浮玻璃底栏之上。
            Spacer(Modifier.navigationBarsPadding().height(100.dp))
        }
    }
}

/** .mconn：已连接绿 / 已关闭灰 / 同步中蓝。 */
@Composable
private fun ConnPill(connection: MeConnection) {
    val (bg, fg) = when (connection.tone) {
        MeValueTone.OK -> AppColors.OkBg to AppColors.OkInk
        MeValueTone.LIVE -> AppColors.LiveBg to AppColors.LiveInk
        MeValueTone.WARN -> AppColors.Sel to AppColors.Ink3
        MeValueTone.NORMAL -> AppColors.Sel to AppColors.Ink3
    }
    Row(
        modifier = Modifier.clip(CircleShape).background(bg).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(fg))
        Spacer(Modifier.width(5.dp))
        Text(connection.text, color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** .label：22 22 7，11.5/600，字距 .04em。 */
@Composable
private fun MeLabel(text: String) {
    Text(
        text,
        color = AppColors.Ink4,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.46.sp,
        modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 7.dp),
    )
}

/** .card：卡片面圆角 20、外距 16（左右）、1px 描边、投影脱开页面底。 */
@Composable
private fun MeGroup(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
    ) { content() }
}

/**
 * .row：15 16 内边距、标题 15/500、值 13.5、箭头 16。
 * 分隔线从文字左缘 16dp 起，不再给图标块让位。
 * 按下底色 #f6f8fb 是原型的 `.row:active`，所以这里不用 Material 水波纹。
 */
@Composable
private fun MeRow(
    row: MeRow,
    divider: Boolean,
    focusRequester: FocusRequester? = null,
    /** 功能引导的锚点等修饰符；页面只挂锚点，不画遮罩。 */
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Column(modifier.fillMaxWidth()) {
        if (divider) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(AppColors.Line))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (pressed) AppColors.Sel else Color.Transparent)
                .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                row.title,
                color = AppColors.Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (row.value.text.isNotEmpty()) {
                Text(
                    row.value.text,
                    color = row.value.tone.color(),
                    fontSize = 13.5.sp,
                    fontWeight = if (row.value.tone == MeValueTone.NORMAL) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("›", color = AppColors.Chevron, fontSize = 16.sp, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

private fun MeValueTone.color(): Color = when (this) {
    MeValueTone.NORMAL -> AppColors.Ink3
    MeValueTone.OK -> AppColors.Ok
    MeValueTone.WARN -> AppColors.Warn
    MeValueTone.LIVE -> AppColors.Live
}
