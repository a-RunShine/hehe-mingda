package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupHost
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 更新对话框的 UI 交互（#361）。
 *
 * 文案与颜色的五态投影已收进 JVM 单测（`UpdateRowToneTest`）；这里只保留
 * 需要真实 Compose 运行时才能验的对话框内容与两个动作。
 */
@RunWith(AndroidJUnit4::class)
class AboutUpdateUiTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun updateDialogShowsVersionNotesAndActions() {
        val popups = PopupController()
        Palettes.current = Palettes.Light
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPopupController provides popups) {
                    Box(Modifier.fillMaxSize()) { PopupHost(popups) }
                }
            }
        }
        compose.runOnIdle {
            popups.show(
                DialogRequest(
                    objectId = "app.update.7",
                    title = "发现新版本 0.2.0",
                    message = "修复若干问题",
                    confirmLabel = "去下载",
                    dismissLabel = "以后再说",
                    onConfirm = {},
                ),
            )
        }

        compose.onNodeWithText("发现新版本 0.2.0").assertIsDisplayed()
        compose.onNodeWithText("修复若干问题").assertIsDisplayed()
        compose.onNodeWithText("去下载").assertIsDisplayed()
        compose.onNodeWithText("以后再说").assertIsDisplayed()
    }
}
