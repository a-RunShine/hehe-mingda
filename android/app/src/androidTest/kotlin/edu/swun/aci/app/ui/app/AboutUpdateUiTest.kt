package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupHost
import edu.swun.aci.app.update.*
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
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

    @Test fun completeManifestSurvivesReopeningPreferences() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = edu.swun.aci.app.update.UpdateManifest(
            versionCode = 123, versionName = "fixture",
            notes = "Test update", pageUrl = "https://example.test/page",
            apkUrl = "https://example.test/app.apk", mirrorApkUrls = listOf("https://mirror.example.test/app.apk"),
            sha256 = "a".repeat(64), apkSize = 12345,
        )
        val first = edu.swun.aci.app.update.UiPreferencesUpdateCheckStore(UiPreferences(context))
        val previous = first.availableManifest
        try {
            first.availableManifest = manifest
            val reopened = edu.swun.aci.app.update.UiPreferencesUpdateCheckStore(UiPreferences(context))
            org.junit.Assert.assertEquals(manifest, reopened.availableManifest)
            org.junit.Assert.assertTrue(reopened.availableManifest!!.supportsInAppInstall())
        } finally {
            first.availableManifest = previous
        }
    }

    private fun restartManifest() = UpdateManifest(9011, "restart", "test", "https://example.test/page",
        "https://example.test/app.apk", listOf("https://mirror.example.test/app.apk"), "f".repeat(64), 16762040L)

    @Test fun persistManifestForProcessRestart() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("process_restart") == "write")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        UiPreferencesUpdateCheckStore(UiPreferences(ctx)).availableManifest = restartManifest()
        // Flush the real SharedPreferences disk writer before the separate instrumentation run.
        assertTrue(ctx.getSharedPreferences("swun_ui_prefs", 0).edit().commit())
    }

    @Test fun freshProcessReadsDownloadMetadata() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("process_restart") == "read")
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val store = UiPreferencesUpdateCheckStore(UiPreferences(ctx))
        assertEquals(restartManifest(), store.availableManifest)
        assertTrue(store.availableManifest!!.supportsInAppInstall())
        store.availableManifest = null
    }

    @Test fun legacyDisplayOnlyCacheForcesFreshMetadataWithoutLosingKnownVersion() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = UiPreferences(ctx)
        val store = UiPreferencesUpdateCheckStore(prefs)
        val saved = store.availableManifest
        val checked = store.lastCheckAtMillis
        try {
            prefs.updateAvailableManifestJson = null
            prefs.updateAvailableVersionCode = 234
            prefs.updateAvailableVersionName = "legacy"
            prefs.updateAvailableNotes = "legacy notes"
            prefs.updateAvailablePageUrl = "https://example.test/page"
            store.lastCheckAtMillis = 123456L
            val migrated = store.availableManifest!!
            assertEquals("legacy", migrated.versionName)
            assertFalse(migrated.supportsInAppInstall())
            assertNull(store.lastCheckAtMillis)
            assertEquals(migrated, UiPreferencesUpdateCheckStore(UiPreferences(ctx)).availableManifest)
        } finally {
            store.availableManifest = saved
            store.lastCheckAtMillis = checked
        }
    }

    @Test fun realDownloadPopupPersistsThroughDownloadPermissionAndInstallerRetry() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val payload = ("fixture update " + System.nanoTime()).toByteArray()
        val checksum = ApkUpdateVerifier.sha256Hex(payload.inputStream())
        val manifest = UpdateManifest(7101, "fixture", "下载验证", "https://example.test/release",
            "https://example.test/app.apk", emptyList(), checksum, payload.size.toLong())
        val releaseRead = CountDownLatch(1)
        val opens = mutableListOf<String>()
        val installs = mutableListOf<File>()
        var permitted = false
        var settingsOpened = false
        var snoozed = false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val fake = UpdatePackageDownloader { url ->
            opens += url.toString()
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getResponseCode() = 200
                override fun getContentLengthLong() = payload.size.toLong()
                override fun getInputStream(): java.io.InputStream {
                    check(releaseRead.await(8, TimeUnit.SECONDS))
                    return payload.inputStream()
                }
            }
        }
        val installer = object : UpdateInstaller {
            override fun canInstall() = permitted
            override fun openPermissionSettings() { settingsOpened = true }
            override fun install(file: File) { installs += file }
        }
        val updater = InAppApkUpdater(ctx, scope, fake, installer, releaseBuild = true)
        val popups = PopupController()
        Palettes.current = Palettes.Light
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalPopupController provides popups) {
                    Box(Modifier.fillMaxSize()) { PopupHost(popups) }
                }
            }
        }
        fun request() = inAppUpdateDialog(manifest, updater, { snoozed = true }, {}, {})
        fun await(label: String, substring: Boolean = false) {
            compose.waitUntil(8_000) { compose.onAllNodesWithText(label, substring).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            compose.runOnIdle { popups.show(request()) }
            compose.onNodeWithText("立即下载更新").assertIsDisplayed().performClick()
            await("正在下载安装包", substring = true)
            compose.onNodeWithText("发现新版本 fixture").assertIsDisplayed()
            // A repeated open of the same update must not reset the transfer.
            compose.runOnIdle {
                popups.show(request())
                assertTrue(updater.state is InAppUpdateState.Downloading)
            }
            releaseRead.countDown()
            await("去开启安装权限")
            compose.onNodeWithText("去开启安装权限").assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertTrue(settingsOpened)
                assertTrue(installs.isEmpty())
                permitted = true
                updater.onResume()
            }
            await("继续安装")
            compose.onNodeWithText("继续安装").assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(2, installs.size)
                assertEquals(1, opens.size)
                assertArrayEquals(payload, installs.singleOrNull()?.readBytes() ?: installs.last().readBytes())
                assertFalse(snoozed)
                assertTrue(updater.state is InAppUpdateState.ReadyToInstall)
            }
        } finally {
            releaseRead.countDown()
            scope.cancel()
        }
    }

    @Test fun verifiedOfficialApkLaunchesAndroidInstallerAndReallyUpgrades() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("system_install") == "true")
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val device = androidx.test.uiautomator.UiDevice.getInstance(inst)
        val manifest = UpdateManifestParser.parse(File(ctx.filesDir, "qa-public-manifest.json").readText())!!
        val fixture = File(ctx.filesDir, "qa-public-official.apk")
        assertTrue(ApkUpdateVerifier.verifyFile(fixture, manifest.sha256) is ApkVerifyResult.Verified)
        val downloader = UpdatePackageDownloader { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getResponseCode() = 200
                override fun getContentLengthLong() = fixture.length()
                override fun getInputStream() = fixture.inputStream()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val installer = AndroidUpdateInstaller(ctx)
        val updater = InAppApkUpdater(ctx, scope, downloader, installer, releaseBuild = true)
        fun snapshot(name: String) {
            val bmp = inst.uiAutomation.takeScreenshot() ?: error("No screenshot")
            try {
                val dir = File(ctx.filesDir, "update-system-qa").apply { mkdirs() }
                File(dir, "$name.png").outputStream().use {
                    check(bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bmp.recycle() }
        }
        fun packageVersion() = device.executeShellCommand("dumpsys package com.hehe.mingda").lineSequence()
            .firstOrNull { "versionName=" in it }?.substringAfter("versionName=")?.trim()
        try {
            assertEquals("0.2.5", packageVersion())
            // Exercise the actual OS permission check on the disposable simulator.
            device.executeShellCommand("appops set ${ctx.packageName} REQUEST_INSTALL_PACKAGES deny")
            inst.runOnMainSync { updater.start(manifest) }
            val deadline = System.currentTimeMillis() + 20_000
            while (updater.state !is InAppUpdateState.NeedsInstallPermission && System.currentTimeMillis() < deadline)
                android.os.SystemClock.sleep(100)
            assertTrue("Permission gate state: ${updater.state}", updater.state is InAppUpdateState.NeedsInstallPermission)
            inst.runOnMainSync { updater.openInstallPermissionSettings() }
            android.os.SystemClock.sleep(500)
            snapshot("permission")
            device.executeShellCommand("appops set ${ctx.packageName} REQUEST_INSTALL_PACKAGES allow")
            device.pressBack()
            android.os.SystemClock.sleep(500)
            inst.runOnMainSync { updater.onResume() }
            val approve = device.wait(androidx.test.uiautomator.Until.findObject(
                androidx.test.uiautomator.By.text(java.util.regex.Pattern.compile("(?i)^(update|install|更新|安装)$"))
            ), 15_000)
            snapshot("installer-confirm")
            assertNotNull("Android system installer action missing", approve)
            approve!!.click()
            val end = System.currentTimeMillis() + 30_000
            while (packageVersion() != "0.2.6" && System.currentTimeMillis() < end)
                android.os.SystemClock.sleep(200)
            snapshot("installer-result")
            assertEquals("0.2.6", packageVersion())
        } finally {
            scope.cancel()
        }
    }

    @Test fun debugBuildCannotStartFormalInAppInstallation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val updater = InAppApkUpdater(ctx, scope)
        val manifest = UpdateManifest(9001, "fixture", "", "https://example.test/page",
            "https://example.test/app.apk", emptyList(), "b".repeat(64), 100L)
        try {
            assertFalse(updater.canUseInAppUpdate(manifest))
            updater.start(manifest)
            assertTrue(updater.state is InAppUpdateState.Failed)
        } finally {
            scope.cancel()
        }
    }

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
