package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.ui.app.guide.GuideStep
import edu.swun.aci.app.ui.app.guide.guideAnchor
import edu.swun.aci.app.ui.app.hehe.HeheExpression
import edu.swun.aci.app.ui.app.hehe.HeheFunCopy
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import java.time.LocalTime

/**
 * 「我的」：身份条 + 一级入口卡 + 「高级 / 排障」折叠入口 + 底部版本行，照 0.2.0 原型的值右置版
 * （`docs/prototype-0.2.0/index.html` 的 `.mehead` / `.label` / `.card` / `.row`）。
 *
 * 「哪几项可见、在哪个分组、写什么字、用什么颜色」全部由 [MeRowProjector] 决定，这里只负责画。
 * 正式包一级页固定 8 项（桌面小组件留在常用区），教学楼位置 / 记录日志收进默认收起的
 * 「高级 / 排障」，测试模拟与快递驿站只在调试包出现（Spec #41）。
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
    /** 取件码原型入口：只有 debuggable 包才会出现测试模拟与快递驿站两行。 */
    pickupCodeEntryVisible: Boolean = false,
    onOpenPickupCode: () -> Unit = {},
    /** 「是否调试包」这一个事实同时决定入口可见性；默认沿用取件码入口的同一份判定。 */
    debugBuild: Boolean = pickupCodeEntryVisible,
    /** 已知有新版本时，「关于」一行右侧显示「有新版本」提示。默认 false 兼容旧调用。 */
    hasUpdate: Boolean = false,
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
        debugBuild = debugBuild,
        hasUpdate = hasUpdate,
    )
    val projection = remember(facts) { MeRowProjector.project(facts) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }

    val rowActions: Map<MeRowId, () -> Unit> = mapOf(
        MeRowId.ACCOUNT to onAccount,
        MeRowId.DUTY to onOpenGuard,
        MeRowId.PERMS to onOpenPerms,
        MeRowId.TIMETABLE to onOpenTConfig,
        MeRowId.SEMESTER_INSIGHT to onOpenSemesterInsight,
        MeRowId.APPEARANCE to onOpenAppearance,
        MeRowId.ABOUT to onOpenAbout,
        MeRowId.ROOMS to onOpenRooms,
        MeRowId.LOG to onOpenLog,
        MeRowId.WIDGETS to onOpenWidgets,
        MeRowId.SIM to onOpenSim,
        MeRowId.PICKUP to onOpenPickupCode,
    )
    val rowModifiers: Map<MeRowId, Modifier> = mapOf(
        // 功能引导第 4 步：入口行与值守二级页的总开关都挂同一个锚点，二级页打开时后者压过这里。
        MeRowId.DUTY to Modifier.guideAnchor(GuideStep.DUTY.id),
        // 功能引导第 3 步：只挂锚点，引导自己决定何时把用户带到这里。
        MeRowId.PERMS to Modifier.guideAnchor(GuideStep.PERMISSIONS.id),
        // 功能引导第 2 步：位置项在折叠区里，仍只挂锚点。
        MeRowId.ROOMS to Modifier.guideAnchor(GuideStep.LOCATION.id),
    )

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
            // .mehead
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

            // 民大时段小语录：只在身份条与第一个分组之间，轻点换当前时段的下一句。
            val nowTime = remember { LocalTime.now() }
            var greetingIndex by rememberSaveable { mutableStateOf(0) }
            val greeting = HeheFunCopy.greetingFor(nowTime, greetingIndex)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(top = 2.dp, bottom = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = AppColors.PressRipple),
                        role = Role.Button,
                        onClickLabel = "换一句",
                        onClick = {
                            greetingIndex = HeheFunCopy.nextGreetingIndex(nowTime, greetingIndex)
                        },
                    )
                    .semantics {
                        contentDescription = "民大时段语录：$greeting，轻点换一句"
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeheMascot(
                    expression = HeheExpression.SMIRK,
                    modifier = Modifier.size(20.dp),
                    reducedMotion = true,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    greeting,
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "换一句",
                    color = AppColors.PrimaryInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            // 一级页：固定 8 项，从投影里逐项取，页面不再自己判断顺序。
            MeLabel("常用")
            MeGroup {
                projection.primary.forEachIndexed { index, row ->
                    val shape = MeRowShapes.row(index, projection.primary.size)
                    MeRow(
                        row = row,
                        divider = index > 0,
                        shape = shape,
                        focusRequester = if (row.id == MeRowId.ACCOUNT) accountFocus else null,
                        modifier = rowModifiers[row.id] ?: Modifier,
                        onClick = { rowActions[row.id]?.invoke() },
                    )
                }
            }

            // 高级 / 排障：默认收起，收起时不占一级版面。
            Spacer(Modifier.height(16.dp))
            MeGroup {
                MeToggleRow(
                    title = "高级 / 排障",
                    expanded = advancedOpen,
                    onClick = { advancedOpen = !advancedOpen },
                )
                if (advancedOpen) {
                    projection.advanced.forEachIndexed { index, row ->
                        val shape = MeRowShapes.row(index, projection.advanced.size)
                        MeRow(
                            row = row,
                            divider = true,
                            shape = shape,
                            modifier = rowModifiers[row.id] ?: Modifier,
                            onClick = { rowActions[row.id]?.invoke() },
                        )
                    }
                }
            }

            if (projection.debug.isNotEmpty()) {
                MeLabel("调试（仅调试包）")
                MeGroup {
                    projection.debug.forEachIndexed { index, row ->
                        val shape = MeRowShapes.row(index, projection.debug.size)
                        MeRow(
                            row = row,
                            divider = index > 0,
                            shape = shape,
                            onClick = { rowActions[row.id]?.invoke() },
                        )
                    }
                }
            }

            // .ver
            Text(
                "${AppIdentity.DISPLAY_NAME} v$versionName · $buildDate",
                color = AppColors.Ink5,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            )
            // 共享的底部安全内边距：滚动内容不被悬浮胶囊与系统导航条压住。
            BottomBarSafeSpacer()
        }
    }
}

/** 卡片内每一行的圆角：首行带上圆角、末行带下圆角，涟漪裁在圆角边界内。 */
private object MeRowShapes {
    private val top = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    private val bottom = RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp)
    private val both = RoundedCornerShape(20.dp)

    fun row(index: Int, count: Int): Shape = when {
        count <= 1 -> both
        index == 0 -> top
        index == count - 1 -> bottom
        else -> RoundedCornerShape(0.dp)
    }
}

/** 折叠入口行：标题 + 展开 / 收起箭头，整行可按压，也带贴合圆角的按压反馈。 */
@Composable
private fun MeToggleRow(
    title: String,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = AppColors.PressRipple),
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            if (expanded) "收起" else "展开",
            color = AppColors.Ink3,
            fontSize = 13.sp,
        )
        LineSvgIcon(
            pathData = if (expanded) LineIcons.CHEVRON_DOWN else LineIcons.CHEVRON_RIGHT,
            color = AppColors.Chevron,
            size = 16.dp,
            strokeWidth = 1.8.dp,
            modifier = Modifier.padding(start = 6.dp),
        )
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
 * 按下反馈是贴合行圆角边界的 Material 涟漪（Spec #41），不再只有整行底色。
 */
@Composable
private fun MeRow(
    row: MeRow,
    divider: Boolean,
    shape: Shape,
    focusRequester: FocusRequester? = null,
    /** 功能引导的锚点等修饰符；页面只挂锚点，不画遮罩。 */
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (divider) {
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(AppColors.Line))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onClick,
                )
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
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_RIGHT,
                color = AppColors.Chevron,
                size = 16.dp,
                strokeWidth = 1.8.dp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

private fun MeValueTone.color(): Color = when (this) {
    MeValueTone.NORMAL -> AppColors.Ink3
    MeValueTone.OK -> AppColors.Ok
    MeValueTone.WARN -> AppColors.Warn
    MeValueTone.LIVE -> AppColors.Live
}
