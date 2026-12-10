package edu.swun.aci.app.ui.app.pickup.platform

import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.pickup.OfficialIdentityCodeState

/**
 * 身份码条码图片：把官方页面投影出的原始字节解码显示。
 *
 * 图片来自官方页面的 `<img>` / `<canvas>` 像素，不重画、不做 OCR；解码失败就如实
 * 提示回官方网页，绝不按数字合成一张「看起来像」的条码。
 */
@Composable
fun PickupBarcodeImage(imageBytes: ByteArray, modifier: Modifier = Modifier) {
    val bitmap = remember(imageBytes) {
        BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "淘宝身份码条码",
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    } else {
        // 纯白底配固定深墨：深色主题的浅色失败字在这里读不出来。
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.Top,
        ) {
            StatusBadge(error = true, foreground = AppColors.BarcodeBadInk)
            Spacer(Modifier.width(8.dp))
            Text(
                "官方条码图片读取失败，请打开官方网页出示。",
                color = AppColors.BarcodeBadInk,
                fontSize = 13.sp,
                textAlign = TextAlign.Start,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 原生全屏纯白大码页（#12）。
 *
 * 进入时把窗口亮度拉到最高并保持屏幕常亮，退出时**逐项恢复**原来的亮度、
 * 常亮与系统栏可见性；`FLAG_SECURE` 若由本页新增也会撤掉，若外层驿站页已加则保留。
 *
 * 页面保持纯白（[AppColors.BarcodeCanvas]）不跟深浅主题，方便驿站出库设备识别。
 */
@Composable
fun PickupBarcodeZoom(
    imageBytes: ByteArray?,
    identity: OfficialIdentityCodeState,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val activity = context.findPickupActivity()

    DisposableEffect(activity, rootView) {
        val window = activity?.window
        val originalBrightness = window?.attributes?.screenBrightness
        val originalKeepScreenOn = rootView.keepScreenOn
        val hadSecure = window?.attributes?.let {
            it.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        } == true
        val hadKeepScreenOn = window?.attributes?.let {
            it.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        } == true

        if (window != null) {
            val attributes = window.attributes
            attributes.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            window.attributes = attributes
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        rootView.keepScreenOn = true

        val insetsController = window?.let { WindowCompat.getInsetsController(it, rootView) }
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())

        onDispose {
            if (window != null) {
                val attributes = window.attributes
                attributes.screenBrightness = originalBrightness
                    ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attributes
                if (!hadSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                if (!hadKeepScreenOn) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            rootView.keepScreenOn = originalKeepScreenOn
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(AppColors.BarcodeCanvas),
    ) {
        if (imageBytes != null) {
            PickupBarcodeImage(
                imageBytes = imageBytes,
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            )
        } else {
            // 纯白底配固定深墨：深色主题的浅色墨字在这里读不出来。
            // 错误态带图标徽，与提示条的 `!` / `i` 约定一致。
            val error = identity is OfficialIdentityCodeState.ProjectionFailed ||
                identity is OfficialIdentityCodeState.LoginRequired ||
                identity is OfficialIdentityCodeState.ChallengeRequired
            val foreground = if (error) AppColors.BarcodeBadInk else AppColors.BarcodeInk
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                StatusBadge(error = error, foreground = foreground)
                Spacer(Modifier.height(10.dp))
                Text(
                    zoomTitle(identity),
                    color = AppColors.BarcodeInk,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    zoomHint(identity),
                    color = AppColors.BarcodeInkMuted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Text(
            "关闭",
            color = AppColors.BarcodeInk,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClose)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )

        Text(
            "屏幕亮度已调至最高，并保持常亮",
            color = AppColors.BarcodeInkMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
        )
    }
}

private fun zoomTitle(identity: OfficialIdentityCodeState): String = when (identity) {
    is OfficialIdentityCodeState.Ready -> "身份码正在重新加载…"
    OfficialIdentityCodeState.Loading -> "身份码正在重新加载…"
    OfficialIdentityCodeState.LoginRequired -> "需要先登录淘宝"
    OfficialIdentityCodeState.ChallengeRequired -> "需要完成安全验证"
    is OfficialIdentityCodeState.ProjectionFailed -> "条码投影失败"
}

private fun zoomHint(identity: OfficialIdentityCodeState): String = when (identity) {
    OfficialIdentityCodeState.Loading,
    is OfficialIdentityCodeState.Ready,
    -> "返回驿站页稍候，等卡片重新显示出条码再点开。"

    OfficialIdentityCodeState.LoginRequired ->
        "返回驿站页，点卡片去官方网页登录淘宝，登录成功后再点开。"

    OfficialIdentityCodeState.ChallengeRequired ->
        "返回驿站页，点卡片去官方网页完成滑块验证后再点开。"

    is OfficialIdentityCodeState.ProjectionFailed ->
        edu.swun.aci.app.ui.app.pickup.PickupCodePolicy.identityFailureHint(identity.reason) +
            "。返回驿站页，点卡片打开官方网页出示。"
}
