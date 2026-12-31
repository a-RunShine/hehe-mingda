package edu.swun.aci.app.ui.seat

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import edu.swun.aci.app.seat.SeatArrivalAssistant
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.seat.LibraryArrivalZone
import kotlinx.coroutines.launch

/** Optional setup stays collapsed outside the booking's primary task. */
@Composable
internal fun SeatArrivalSetup(reflowEnabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<LibraryArrivalZone?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { revision++ }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                revision++
                SeatArrivalAssistant.syncCurrent(context)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val precise = remember(revision) { SeatArrivalAssistant.preciseAllowed(context) }
    val background = remember(revision) { SeatArrivalAssistant.backgroundAllowed(context) }
    val configured = remember(revision) { LibraryArrivalZone.entries.filter { SeatArrivalAssistant.configured(context, it) }.toSet() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        FinderLink(if (expanded) "收起到馆提醒设置" else "到馆提醒 · " +
            if (configured.isNotEmpty() && background) "已设置" else "未开启") { expanded = !expanded }
        ReflowSlot(visible = expanded, modifier = Modifier.fillMaxWidth(), enabled = reflowEnabled) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("仅在 Hehe 已确认预约的提醒时段内识别图书馆附近，并自动核验学校记录。需要现场验证时仍按学习通提示办理。",
                    color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                Text("在对应馆区现场设置一次位置。位置仅保存在本机，不上传，不作为签到凭证。",
                    color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                if (Build.VERSION.SDK_INT < 30) {
                    Text("此版本到馆定位需 Android 11 或更新版本。", color = AppColors.Ink2, fontSize = 12.sp)
                } else if (!precise) {
                    FinderLink("允许精确定位") {
                        launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    }
                } else {
                    if (!background) FinderLink("允许锁屏到馆提醒（系统定位设置）") {
                        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}"))) }
                        note = "在系统权限中选择位置 → 始终允许；也可以保持关闭。"
                    }
                    for (zone in LibraryArrivalZone.entries) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(zone.label, color = AppColors.Ink2, fontSize = 13.sp)
                            if (zone in configured) {
                                FinderLink("已设置 · 清除") {
                                    SeatArrivalAssistant.clear(context, zone)
                                    revision++
                                    note = "已关闭${zone.label}到馆提醒。"
                                }
                            } else FinderLink(if (busy == zone) "定位中…" else "现场设置${zone.label}") {
                                if (busy == null) {
                                    busy = zone
                                    note = null
                                    scope.launch {
                                        try {
                                            note = if (SeatArrivalAssistant.calibrateHere(context, zone))
                                                "${zone.label}位置已保存。" else "未取得新鲜精确的位置，暂未保存。请在馆内或入口重试。"
                                        } finally { busy = null; revision++ }
                                    }
                                }
                            }
                        }
                    }
                }
                note?.let { Text(it, color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp) }
            }
        }
    }
}
