package edu.swun.aci.app.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.update.UpdateCheckPhase
import edu.swun.aci.app.update.UpdateManifest
import edu.swun.aci.app.update.UpdateUiState
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HeheTapEasterEggReducer
import edu.swun.aci.app.ui.app.hehe.HeheTapEasterEggState
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupActionStyle
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import kotlinx.coroutines.delay

/**
 * 「我的」的二级页，照原型 v3.34.1 的 `.subpage`（index.html L543–548 CSS、
 * L2267 起 `SUB` 各页内容）：整屏白底从右侧滑入，头部左「‹ 我的」、标题居中、1px 分隔线。
 *
 * 这一层只画外壳与行，业务全部走先锋版既有接口（配置读写、权限跳转、探活、教室确认、账本读取）。
 * 「关于」也走这一层（原型 `SUB.about`），返回路径仍是 [SecondaryLayer.ME_SUB]。
 * 进出转场由 [AppRoot] 按 [NavMotionPolicy] 统一承载，这里只负责把内容画出来。
 */
enum class MeSub(val title: String) {
    GUARD("自动值守"),
    PERMS("权限检查"),
    SIM("测试模拟"),
    ROOMS("教学楼位置"),
    ACCOUNT("账号状态"),
    BUS("校车"),
    TCONFIG("课表配置"),
    INSIGHT("洞察配置"),
    SEMESTER_INSIGHT("学期洞察"),
    LOG("记录日志"),
    APPEARANCE("外观"),
    ABOUT("关于"),
}

@Composable
fun MeSubPage(
    sub: MeSub,
    onBack: () -> Unit,
    backLabel: String = "我的",
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBack,
                    )
                    .padding(vertical = 4.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackChevron()
                Text(backLabel, color = AppColors.Ink2, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            Text(
                sub.title,
                color = AppColors.Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight(650),
                letterSpacing = (-0.15).sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 56.dp),
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 40.dp),
            content = content,
        )
    }
}

@Composable
private fun BackChevron() {
    Canvas(Modifier.size(19.dp)) {
        val w = size.width
        val h = size.height
        val p = Path().apply {
            moveTo(w * 0.6f, h * 0.22f)
            lineTo(w * 0.34f, h * 0.5f)
            lineTo(w * 0.6f, h * 0.78f)
        }
        drawPath(
            p,
            color = AppColors.Ink2,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 分组标题（原型 `.melabel` 同款：11.5/600、字距 .04em）。 */
@Composable
fun SubSection(title: String, trailing: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 16.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = AppColors.Ink4,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.46.sp,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) trailing()
    }
}

/** 卡片面（浅色白卡、深色抬升面；圆角 20、左右 16、1px 描边、投影把卡片从页面底上托起来）。 */
@Composable
fun SubCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
        content = content,
    )
}

/** 一行：标题 14.5/500 + 副行 12 + 右侧控件；[onClick] 非空时整行可点。 */
@Composable
fun SubRow(
    title: String,
    subtitle: String? = null,
    divider: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** 副行颜色；默认次文字。检查失败这类状态行改用失败色，仍与文字一起表达结果。 */
    subtitleColor: Color = AppColors.Ink3,
    trailing: @Composable (() -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(modifier)
                .then(
                    if (onClick != null) {
                        // 列表行按压反馈：贴合卡片外圆角边界的涟漪（Spec #41）。
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(color = AppColors.PressRipple),
                            onClick = onClick,
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = AppColors.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, color = subtitleColor, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            }
        }
    }
}

/**
 * 开关行：品牌红当选中色，尺寸按原型 `.sw`（44×26）缩到同观感。
 *
 * 选中轨道用主色填充而不是深色下的提亮档 [AppColors.NavActive]：滑块是白的，
 * 白滑块对 `#E47974` 只有 2.88:1，低于非文字控件 3:1 的底线；主色填充两档都 ≥ 4.5:1。
 */
@Composable
fun SubSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    divider: Boolean = false,
    /** 功能引导的锚点等修饰符；照 [SubRow] 的做法透传，不在这里另画遮罩。 */
    modifier: Modifier = Modifier,
    onChange: (Boolean) -> Unit,
) {
    SubRow(title, subtitle, divider, modifier = modifier) {
        Box(Modifier.size(44.dp, 26.dp), contentAlignment = Alignment.CenterEnd) {
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                modifier = Modifier.graphicsLayer {
                    scaleX = 0.84f
                    scaleY = 0.84f
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AppColors.OnPrimary,
                    checkedTrackColor = AppColors.Primary,
                    uncheckedThumbColor = AppColors.OnPrimary,
                    uncheckedTrackColor = AppColors.SwitchTrackOff,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
    }
}

/** 值 + 「›」，点开选一个预设值（原型 `.pickRow`）。 */
@Composable
fun SubPickRow(
    label: String,
    value: String,
    options: List<String>,
    divider: Boolean = false,
    onPick: (String) -> Unit,
) {
    val popups = LocalPopupController.current
    // 关闭后焦点回这一行；它比弹窗活得久，进入弹窗之前就记住。
    val rowFocus = remember { FocusRequester() }
    // 每个设置项一个固定的对象标识：同一项重复打开就地更新，不同项按队列规则排队。
    val objectId = "me.subPick.$label"
    SubRow(
        label,
        divider = divider,
        modifier = Modifier.focusRequester(rowFocus),
        onClick = {
            popups.show(
                DialogRequest(
                    objectId = objectId,
                    title = label,
                    dismissLabel = "取消",
                    onConfirm = {},
                    trigger = PopupTrigger(returnFocus = rowFocus),
                    body = {
                        Column(
                            Modifier
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            options.forEach { option ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            onPick(option)
                                            // 选值本身就是关闭动作，不经过底部按钮。
                                            popups.dismiss(objectId)
                                        }
                                        .padding(horizontal = 8.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(option, color = AppColors.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                    if (option == value) Text("当前", color = AppColors.NavActive, fontSize = 11.5.sp)
                                }
                            }
                        }
                    },
                ),
            )
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, color = AppColors.Ink3, fontSize = 13.sp)
            Spacer(Modifier.width(4.dp))
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_RIGHT,
                color = AppColors.Ink5,
                size = 14.dp,
                strokeWidth = 1.8.dp,
            )
        }
    }
}

/** 主按钮：墨色底（原型 `.btn`）；次按钮白底 + 描边。 */
@Composable
fun SubButton(
    text: String,
    primary: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .height(46.dp)
            .clip(shape)
            .background(if (primary) AppColors.Primary else AppColors.Card)
            .border(1.dp, if (primary) Color.Transparent else AppColors.Line, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) AppColors.OnPrimary else AppColors.Ink2,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 「我的 → 外观」：浅色 / 深色 / 跟随系统三选一（#314）。
 *
 * 选中态用品牌红（深色下是提亮档 [AppColors.NavActive]），不额外维护一套主题色。
 * 选择本身立刻写偏好并让根部重组，不重建 Activity，所以这个二级页会留在原地。
 */
@Composable
fun AppearanceSubContent(
    appearance: Appearance,
    onSelect: (Appearance) -> Unit,
) {
    SubSection("外观")
    SubCard {
        Appearance.entries.forEachIndexed { index, option ->
            SubRow(
                title = option.label,
                subtitle = when (option) {
                    Appearance.LIGHT -> "始终使用浅色，不受系统深浅影响。"
                    Appearance.DARK -> "始终使用深色，不受系统深浅影响。"
                    Appearance.SYSTEM -> "跟随系统：系统切到深色时 App 一起变深。"
                },
                divider = index > 0,
                onClick = { onSelect(option) },
            ) {
                if (option == appearance) {
                    Text(
                        "✓",
                        color = AppColors.NavActive,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
    SubNote("手动选择后以你的选择为准：系统怎么变，App 都保持你选的外观。")
}

/**
 * 关于页展示的公开链接：只在这里收口，避免地址散落在界面各处。
 */
object AboutLinks {
    const val REPO_URL = "https://github.com/a-RunShine/hehe-mingda"
    const val AUTHOR_URL = "https://github.com/a-RunShine"
}

/**
 * 「关于」正文。主界面和截图夹具共用这一份，避免弹窗和二级页各写一套。
 *
 * 顶部是应用标识区（图标、应用名、版本与一句话定位）；下面依次是
 * 链接与更新、默认折起的隐私与免责说明、底部克制的支持与重置操作。
 * 课表用当前学期名；还没登录就写「未登录」。不写死人名。
 * 版本只拼调用方传来的 [versionName]（主界面来自 BuildConfig.VERSION_NAME）。
 * 应用名与桌面图标名共用 [AppIdentity.DISPLAY_NAME]，不另写一份字面量。
 * 外部链接交给 [onOpenUrl] 打开（主界面走系统浏览器）。
 */
@Composable
fun AboutSubContent(
    versionName: String,
    termName: String,
    loggedIn: Boolean,
    onReadNotice: () -> Unit,
    onLogout: () -> Unit,
    onReplayGuide: () -> Unit = {},
    /** 检查更新状态；默认空闲，截图夹具与旧调用点无需改动。 */
    update: UpdateUiState = UpdateUiState(),
    onCheckUpdate: () -> Unit = {},
    /** 已知新版本时直接重开缓存弹窗（离线也能看说明、点「去下载」）。 */
    onOpenAvailableUpdate: (UpdateManifest) -> Unit = {},
    /** 已知新版本时强制重新联网检查最新。 */
    onRecheckUpdate: () -> Unit = onCheckUpdate,
    onReportIssue: (() -> Unit)? = null,
    /** 打开外部链接（GitHub 仓库 / 作者主页）；默认空实现，旧调用点无需改动。 */
    onOpenUrl: (String) -> Unit = {},
) {
    val popups = LocalPopupController.current
    // 关闭确认框后焦点回到这一行；它比弹窗活得久，进入弹窗之前就记住。
    val logoutFocus = remember { FocusRequester() }
    var privacyExpanded by rememberSaveable { mutableStateOf(false) }
    val timetable = if (loggedIn && termName.isNotBlank()) termName else "未登录"
    val newVersion = update.available
    val checking = update.phase == UpdateCheckPhase.CHECKING
    val updateTone = updateRowTone(update, Palettes.current)
    SubGap(14)
    AboutHeader(
        versionName = versionName,
        newVersion = newVersion?.versionName,
        timetable = timetable,
    )
    SubSection("链接与更新")
    SubCard {
        SubRow(
            title = "GitHub 仓库",
            subtitle = "github.com/a-RunShine/hehe-mingda",
            onClick = { onOpenUrl(AboutLinks.REPO_URL) },
        ) { SubChevron() }
        SubRow(
            title = "作者主页",
            subtitle = "github.com/a-RunShine",
            divider = true,
            onClick = { onOpenUrl(AboutLinks.AUTHOR_URL) },
        ) { SubChevron() }
        SubRow(
            title = "检查更新",
            subtitle = updateTone.label,
            subtitleColor = updateTone.color,
            divider = true,
            // 已知新版本时优先直开缓存弹窗：不联网也能看更新说明、点「去下载」。
            onClick = when {
                checking -> null
                newVersion != null -> ({ onOpenAvailableUpdate(newVersion) })
                else -> onCheckUpdate
            },
            trailing = if (checking) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = AppColors.Ink3,
                        strokeWidth = 1.8.dp,
                    )
                }
            } else {
                ({ SubChevron() })
            },
        )
        if (newVersion != null && !checking) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            Text(
                "重新检查最新版本",
                color = AppColors.Ink3,
                fontSize = 12.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = AppColors.PressRipple),
                        onClick = onRecheckUpdate,
                    )
                    .padding(horizontal = 16.dp, vertical = 11.dp),
            )
        }
    }
    SubSection("隐私与免责")
    SubCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = { privacyExpanded = !privacyExpanded },
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("隐私与免责说明", color = AppColors.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "非学校官方 · 凭据只存本机 · 无上传 / 统计 / 广告",
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                if (privacyExpanded) "收起" else "展开",
                color = AppColors.NavActive,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        if (privacyExpanded) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            Text(
                "面向西南民族大学学生的课表与签到辅助工具，不是学校官方应用。" +
                    "课表来自你本人登录教务后的同步，以教务系统公布的为准。" +
                    "健康分、坐牢指数这些统计不构成医学或学业评价。\n\n" +
                    "凭据用 Android Keystore + Tink 加密后只保存在本机；" +
                    "课表、设置与记录同样只在本机，不上传任何服务器，没有统计，也没有广告。",
                color = AppColors.Ink3,
                fontSize = 12.sp,
                lineHeight = 19.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            )
        }
    }
    SubSection("支持与重置")
    SubCard {
        AboutActionRow("重新阅读使用须知", AppColors.Ink2, onClick = onReadNotice)
        AboutActionRow(
            "重新看功能引导",
            AppColors.Ink2,
            divider = true,
            onClick = onReplayGuide,
        )
        if (onReportIssue != null) {
            AboutActionRow(
                "上报问题",
                AppColors.Ink2,
                divider = true,
                onClick = onReportIssue,
            )
        }
        if (loggedIn) {
            AboutActionRow(
                "清除本机凭据并退出登录",
                AppColors.Bad,
                divider = true,
                focusRequester = logoutFocus,
            ) {
                // 业务副作用仍然由 onLogout 负责（清凭据 / 删课表 / 取消闹钟）；
                // 这里只把「问一句」交给弹窗系统，外观、动效、返回键和焦点都由宿主接管。
                popups.show(
                    DialogRequest(
                        objectId = "me.about.logout",
                        title = "退出登录？",
                        message = "会清除本机保存的教务凭据，课表缓存一并删除；已排定的值守闹钟会取消。",
                        confirmLabel = "退出登录",
                        dismissLabel = "再想想",
                        confirmStyle = PopupActionStyle.DESTRUCTIVE,
                        trigger = PopupTrigger(returnFocus = logoutFocus),
                        onConfirm = onLogout,
                    ),
                )
            }
        }
    }
}

@Composable
private fun AboutHeader(
    versionName: String,
    newVersion: String?,
    timetable: String,
) {
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    var eggState by remember { mutableStateOf(HeheTapEasterEggState()) }
    LaunchedEffect(eggState.tapCount) {
        if (eggState.message != null) {
            delay(2600L)
            eggState = eggState.copy(message = null)
        }
    }
    SubCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, AppColors.CardLine, RoundedCornerShape(16.dp))
                    .semantics { contentDescription = "民大,Hehe 图标，轻点有隐藏表情" }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = AppColors.PressRipple),
                        role = Role.Button,
                        onClick = {
                            val next = HeheTapEasterEggReducer.onTap(eggState, System.currentTimeMillis())
                            eggState = next
                            if (next.hapticNow && !reducedMotion) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        },
                    ),
            ) {
                HeheMascot(
                    expression = eggState.expression,
                    modifier = Modifier.fillMaxSize(),
                    reducedMotion = reducedMotion,
                    bgColor = AppColors.MascotBg,
                    glyphColor = AppColors.MascotGlyph,
                    contentDescription = AppIdentity.DISPLAY_NAME,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    AppIdentity.DISPLAY_NAME,
                    color = AppColors.Ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.2).sp,
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("v$versionName", color = AppColors.Ink3, fontSize = 12.5.sp)
                    if (newVersion != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "有新版本",
                            color = AppColors.Warn,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                eggState.message?.let { message ->
                    Spacer(Modifier.height(5.dp))
                    Text(
                        message,
                        color = AppColors.PrimaryInk,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            Text(
                "面向西南民族大学学生的课表与签到辅助工具，不是学校官方应用。",
                color = AppColors.Ink2,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
            Spacer(Modifier.height(5.dp))
            Text("当前课表 · $timetable", color = AppColors.Ink3, fontSize = 12.sp)
        }
    }
}

@Composable
private fun AboutActionRow(
    title: String,
    color: Color,
    divider: Boolean = false,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Text(
            title,
            color = color,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp, vertical = 13.dp),
        )
    }
}

/** 说明块（原型 `.snote`）：12/1.6 ink3。 */
@Composable
fun SubNote(text: String) {
    Text(
        text,
        color = AppColors.Ink3,
        fontSize = 12.sp,
        lineHeight = 19.sp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp),
    )
}

@Composable
fun SubGap(height: Int = 16) {
    Spacer(Modifier.height(height.dp))
}

/**
 * 带输入框的行（原型 `.finp`）：标题在左，输入贴在行内。
 *
 * `numeric` 走数字键盘且右对齐（年学费 / 学分，`.tcredit` 宽 58）；纯文本左对齐
 * （原型 `.termone`。课表配置里的学期名称别名已按 Spec #53 移除，现仅年学费使用）。
 */
@Composable
fun SubInputRow(
    title: String,
    subtitle: String? = null,
    value: String,
    numeric: Boolean = false,
    divider: Boolean = false,
    focusRequester: FocusRequester? = null,
    onValue: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (title.isNotEmpty()) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = AppColors.Ink, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    if (subtitle != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(subtitle, color = AppColors.Ink3, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
                Spacer(Modifier.width(12.dp))
            }
            BasicTextField(
                value = value,
                onValueChange = onValue,
                singleLine = true,
                textStyle = TextStyle(
                    color = AppColors.Ink,
                    fontSize = if (numeric) 14.sp else 15.sp,
                    textAlign = if (numeric) TextAlign.End else TextAlign.Start,
                    fontFeatureSettings = if (numeric) "tnum" else null,
                ),
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                ),
                cursorBrush = SolidColor(AppColors.NavActive),
                modifier = Modifier
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .then(if (numeric) Modifier.width(58.dp) else Modifier.fillMaxWidth()),
            )
        }
    }
}

/** 一行按钮式文字（原型 `.sabtn`：默认态品牌红，改过转灰）。 */
@Composable
fun SubSectionAction(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) AppColors.NavActive else AppColors.Ink4,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

/** 只读「标签 + 右值」。 */
@Composable
fun SubInfoRow(label: String, value: String, warn: Boolean = false, divider: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, color = AppColors.Ink, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
            Text(value, color = if (warn) AppColors.Warn else AppColors.Ink3, fontSize = 12.5.sp)
        }
    }
}

/** 行尾的矢量折角（原型 `.ch`）：能点进去的行都要有，缺了整行读起来像纯文本。 */
@Composable
fun SubChevron() {
    LineSvgIcon(
        pathData = LineIcons.CHEVRON_RIGHT,
        color = AppColors.Ink5,
        size = 15.dp,
        strokeWidth = 1.8.dp,
        modifier = Modifier.padding(start = 6.dp),
    )
}

/** 右侧一个值 + 行尾箭头（原型 `.sv` + `.ch`，如洞察配置的「打开」）。 */
@Composable
fun SubValueArrow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = AppColors.Ink3, fontSize = 13.sp)
        SubChevron()
    }
}

/** 徽章 + 行尾箭头（原型 `.sv` 后面紧跟 `.ch`，能点进去的行都是这个组合）。 */
@Composable
fun SubBadgeArrow(text: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SubBadge(text, ok)
        SubChevron()
    }
}

/** 状态徽章：原型 `.sv` 那套（已允许 / 去允许）。 */
@Composable
fun SubBadge(text: String, ok: Boolean) {
    val bg = if (ok) AppColors.OkBg else AppColors.WarnBg
    val fg = if (ok) AppColors.OkInk else AppColors.WarnInk
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(RoundedCornerShape(999.dp)).background(fg))
        Spacer(Modifier.width(5.dp))
        Text(text, color = fg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}
