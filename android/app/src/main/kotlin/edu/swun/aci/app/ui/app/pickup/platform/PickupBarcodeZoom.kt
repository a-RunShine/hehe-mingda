package edu.swun.aci.app.ui.app.pickup.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
        Text(
            "官方条码图片读取失败，请打开官方网页出示。",
            color = AppColors.BadInk,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = modifier,
        )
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
fun PickupBarcodeZoom(imageBytes: ByteArray?, onClose: () -> Unit) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val activity = context.findActivity()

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
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "身份码正在重新加载…",
                    color = AppColors.Ink,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "返回驿站页稍候，等卡片重新显示出条码再点开。",
                    color = AppColors.Ink3,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Text(
            "关闭",
            color = AppColors.Ink,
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
            color = AppColors.Ink3,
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

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
