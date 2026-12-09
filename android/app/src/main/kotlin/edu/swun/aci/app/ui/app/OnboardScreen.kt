package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 首登引导（原型 onboard.html v1.1.1 的 Compose 版）。
 *
 * 刻意**没有**步骤条、课表文件导入、通知抽屉：陛下验收的最终形态就是
 * 「欢迎语 + 须知/免责/本地存储 + 勾选 + 登录账号」。首屏文案不出现行话。
 * 返回是页内 54dp 顶栏里的裸折角，与标题区上下分开，不再挤在一起。
 */
@Composable
fun OnboardScreen(
    onBack: (() -> Unit)? = null,
    onLogin: () -> Unit,
    alreadyLoggedIn: Boolean = false,
) {
    var agreed by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SwunColors.Bg)
            .statusBarsPadding(),
    ) {
        // 首次启动必须走完引导，所以不画返回；从「关于」重新打开时才给退路。
        FlowTopBar(onBack = onBack)
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                SwunColors.Accent.copy(alpha = 0f),
                                SwunColors.AccentSoft,
                                SwunColors.Accent.copy(alpha = 0.04f),
                                SwunColors.Accent.copy(alpha = 0f),
                            ),
                        ),
                    )
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 26.dp),
            ) {
                Text("欢迎使用", color = SwunColors.Ink, fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(9.dp))
                Text("登录账号后，自动同步本学期课表。", color = SwunColors.Sub, fontSize = 14.sp, lineHeight = 24.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "本 APP 仅供学习娱乐参考",
                    color = SwunColors.AccentDeep,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp)
                    .border(1.dp, SwunColors.Line, RoundedCornerShape(18.dp))
                    .background(SwunColors.NoticeBg, RoundedCornerShape(18.dp))
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(SwunColors.AccentSoft, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    LineSvgIcon(
                        pathData = LineIcons.LOCK,
                        color = SwunColors.AccentDeep,
                        size = 17.dp,
                        strokeWidth = 1.8.dp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    Text(
                        "所有信息仅保存在你的设备本地，开发者无法获取。",
                        color = SwunColors.AccentDeep,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 21.sp,
                    )
                }
                NoticeSection(
                    "使用须知",
                    listOf(
                        "本应用是面向西南民族大学学生的课表辅助工具，非学校官方应用，与学校官方系统无隶属关系。",
                        "课表与成绩来自你本人登录后的同步；一切以学校官方公布为准。",
                        "洞察页的健康分、坐牢指数等为娱乐化统计，仅供趣味参考，不构成医学或学业评价。",
                    ),
                )
                NoticeSection(
                    "免责声明",
                    listOf(
                        "因官方接口调整、网络故障或学校政策变化导致的同步失败、数据延迟或功能不可用，开发者不承担责任。",
                        "账号密码由你自行保管；因泄露凭据或在他人设备登录造成的损失，由你自行承担。",
                        "成绩认定以学校官方记录为准，开发者不对任何认定结果负责。",
                        "本应用按「现状」提供，不承诺持续更新、永久可用或满足你的全部预期。",
                    ),
                )
                NoticeSection(
                    "数据存储与隐私",
                    listOf(
                        "账号凭据、课表、成绩与全部设置只保存在你的设备本地，不上传任何服务器。",
                        "开发者没有后台与账号体系，无法查看、获取或恢复你的任何数据。",
                        "同步请求只发生在你的设备与学校官方系统之间；卸载应用或清除本地数据后，信息即被删除且无法找回。",
                        "不内置第三方统计与广告 SDK，不收集设备标识、位置或使用行为。",
                    ),
                )
                Spacer(Modifier.height(15.dp))
                Text("勾选同意上述说明后，才可登录。", color = SwunColors.Placeholder, fontSize = 12.sp, lineHeight = 19.sp)
            }
            Spacer(Modifier.height(18.dp))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(SwunColors.Surface)
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Checkbox(
                    checked = agreed,
                    onCheckedChange = { agreed = it },
                    colors = CheckboxDefaults.colors(
                        checkedColor = SwunColors.Accent,
                        uncheckedColor = SwunColors.Placeholder,
                    ),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "我已阅读并同意《使用须知》、《免责声明》与《数据存储与隐私》说明",
                    color = SwunColors.Sub,
                    fontSize = 12.sp,
                    lineHeight = 20.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            PrimaryButton(
                text = if (alreadyLoggedIn) "已阅读，返回" else "登录账号",
                enabled = agreed,
                onClick = {
                    if (alreadyLoggedIn) (onBack ?: onLogin)() else onLogin()
                },
            )
        }
    }
}

@Composable
private fun NoticeSection(title: String, items: List<String>) {
    Spacer(Modifier.height(18.dp))
    Text(title, color = SwunColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(7.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { index, item ->
            Text(
                "${index + 1}. $item",
                color = SwunColors.Sub,
                fontSize = 12.sp,
                lineHeight = 22.sp,
            )
        }
    }
}
