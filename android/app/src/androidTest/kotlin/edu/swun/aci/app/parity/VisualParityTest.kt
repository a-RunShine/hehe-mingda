package edu.swun.aci.app.parity

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.regex.Pattern
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import edu.swun.aci.app.cred.CredentialVault
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.ResolvedAppearance
import edu.swun.aci.app.ui.app.UiPreferences
import edu.swun.aci.app.widget.PlainMediumWidgetProvider
import edu.swun.aci.app.widget.PlainPainter
import edu.swun.aci.app.widget.PlainSmallWidgetProvider
import edu.swun.aci.app.widget.SignMediumWidgetProvider
import edu.swun.aci.app.widget.SignPainter
import edu.swun.aci.app.widget.SignSmallWidgetProvider
import edu.swun.aci.app.widget.WidgetLesson
import edu.swun.aci.app.widget.WidgetSnapshotPlanner
import edu.swun.aci.app.widget.WidgetSurface
import edu.swun.aci.app.widget.WidgetUpdater
import edu.swun.aci.app.widget.WidgetWeather
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Test

private const val OFFICIAL_VERIFY = "前往官方页面完成验证"
private const val ACCOUNT_LABEL = "账号"
private const val PASSWORD_LABEL = "密码"
private const val LOGIN_LABEL = "登录"
private const val WRONG_COPY = "账号或密码错误"
private const val WRONG_HINT = "核对账号与官方密码"
private const val HOME_BOTTOM_COURSE = "大学物理"
private const val HOME_BOTTOM_TEACHER = "丙老师"
private const val SCHEDULE_BOTTOM_COURSE = "实验物理"
private const val SCHEDULE_BOTTOM_TEACHER = "丁老师"

/**
 * 把有课的页面截下来，并试着把四张桌面组件钉到主屏。
 *
 * 写入的课表和口令都是 [ParityFixture] 里的假数据。跑完后由宿主 `pm clear`。
 */
class VisualParityTest {

    /** 深色这一遍的截图前缀；浅色为空。只影响文件名，不改场景内容。 */
    private var shotPrefix = ""

    /**
     * 浅色与深色各跑一遍，同一组场景逐张对照。
     *
     * 浅色沿用原来的文件名；深色统一加 `dark-` 前缀（例如 `home.png` 对
     * `dark-home.png`）。两遍走的是同一个组合根（[ParityScreens] → `AppThemeHost`），
     * 差别只有外观设置这一项。
     */
    @Test
    fun captureScreens() {
        capturePass(dark = false)
        capturePass(dark = true)
    }

    private fun capturePass(dark: Boolean) {
        shotPrefix = if (dark) "dark-" else ""
        val waits = linkedMapOf(
            "home" to 900L,
            "home-duty-off" to 900L,
            "shell-home" to 1200L,
            // 学期洞察二级页：整页一张 + 逐卡各一张。逐卡夹具属于该二级页，
            // 不再有「首页九卡」口径（#356 首页轮播已退场）。
            "semester-insight" to 2600L,
            "semester-insight-tuition" to 2600L,
            "semester-insight-period" to 2600L,
            "semester-insight-type" to 2600L,
            "semester-insight-density" to 2600L,
            "semester-insight-health" to 2600L,
            "semester-insight-prison" to 2600L,
            "semester-insight-free" to 2600L,
            "schedule" to 800L,
            "shell-schedule" to 1200L,
            "schedule-prev-week" to 800L,
            "drawer-today" to 900L,
            "drawer-archive" to 900L,
            "map" to 1800L,
            "me" to 800L,
            "me-appearance" to 800L,
            "me-widgets-added" to 800L,
            "onboard" to 800L,
            "onboard-logged-in" to 800L,
            "login-entry" to 1400L,
            "login-wrong" to 1400L,
            "login-rushi" to 1400L,
            "login-api" to 1400L,
            "guide-spotlight" to 1200L,
            "building-location" to 900L,
            "bus" to 1600L,
            "bus-night" to 1600L,
            "home-warning-single" to 900L,
            "home-warning-multi" to 900L,
            "shell-home-warning" to 1000L,
            "sign-failure" to 900L,
            "popup-dialog" to 800L,
            "popup-float" to 900L,
            "popup-sheet" to 1200L,
            "snackbar" to 700L,
        )
        val device = device()
        val loginAnchors = linkedMapOf<String, LoginAnchors>()
        for ((name, waitMs) in waits) {
            show(name, dark)
            try {
                device.waitForIdle()
                Thread.sleep(waitMs)
                if (name == "login-entry" || name == "login-wrong" || name == "login-rushi" || name == "login-api") {
                    val anchors = readLoginAnchors(device, name)
                    loginAnchors[name] = anchors
                    if (name == "login-rushi") {
                        val official = device.findObject(By.text(OFFICIAL_VERIFY))
                            ?: error("login-rushi 没有「$OFFICIAL_VERIFY」")
                        check(official.visibleBounds.top >= anchors.loginBottom) {
                            "官方验证按钮应该画在登录按钮下面：" +
                                "officialTop=${official.visibleBounds.top} loginBottom=${anchors.loginBottom}"
                        }
                    }
                    if (name != "login-api") {
                        assertLoginNodes(device, name)
                    }
                    if (loginAnchors.size == 4) {
                        assertLoginAnchorsStable(loginAnchors)
                    }
                }
                shot(name)
                if (name == "home") {
                    device.swipe(540, 1900, 540, 500, 30)
                    Thread.sleep(400)
                    shot("home-today")
                }
                if (name == "schedule") {
                    device.swipe(540, 1900, 540, 700, 30)
                    Thread.sleep(400)
                    shot("schedule-lower")
                }
                if (name == "shell-home" || name == "shell-schedule") {
                    assertShellChrome(device, name)
                    scrollToBottom(device)
                    val scrolled = if (name == "shell-home") "shell-home-scrolled" else "shell-schedule-scrolled"
                    shot(scrolled)
                    assertShellClearance(device, name)
                }
                if (name == "me") {
                    device.swipe(540, 1900, 540, 600, 30)
                    Thread.sleep(400)
                    shot("me-lower")
                    // 桌面小组件留在「我的」一级列表：不展开折叠区也能直接看到。
                    val primaryWidgets = device.wait(Until.findObject(By.text("桌面小组件")), 2_000)
                        ?: error("我的页一级列表没有「桌面小组件」")
                    val advanced = device.wait(Until.findObject(By.text("高级 / 排障")), 2_000)
                        ?: error("我的页没有「高级 / 排障」折叠入口")
                    check(primaryWidgets.visibleBounds.top < advanced.visibleBounds.top) {
                        "桌面小组件没有排在一级列表里（应在高级 / 排障折叠入口上方）"
                    }
                    advanced.click()
                    Thread.sleep(600)
                    shot("me-advanced-expanded")
                    // 展开折叠区后，桌面小组件仍只在上面的一级列表出现一次，不重复收进折叠区。
                    val widgetsRows = device.findObjects(By.text("桌面小组件"))
                    check(widgetsRows.size == 1) {
                        "展开折叠区后桌面小组件出现 ${widgetsRows.size} 次（应只在一级列表出现一次）"
                    }
                    // 桌面小组件弹层：分组、组件本体与手动路径都要真的画出来。
                    widgetsRows.first().click()
                    Thread.sleep(600)
                    shot("me-widgets")
                    // 点整行看桌面原比例大图，返回后弹层还在。
                    device.wait(Until.findObject(By.desc("签到 · 小")), 2000)?.click()
                    Thread.sleep(600)
                    shot("me-widget-preview")
                    // 点标题不该关预览：只有舞台空白和返回按钮才回列表。
                    device.wait(Until.findObject(By.text("签到 · 小")), 2000)?.click()
                    Thread.sleep(300)
                    check(device.findObject(By.text("添加到桌面")) != null) {
                        "点预览标题把预览关掉了"
                    }
                    // 返回键统一由真实主壳的宿主处理；截图夹具不重复挂 BackHandler
                    // （`test_android_popup_contract.py` 守这条纪律），所以点可见的返回按钮。
                    val previewBack = device.wait(Until.findObject(By.text("返回")), 2_000)
                        ?: error("预览层没有「返回」")
                    previewBack.click()
                    // 关闭有淡出动画，慢模拟器上 300ms 不够；按节点出现与否等，不定死睡眠。
                    check(device.wait(Until.findObject(By.text("签到")), 2_000) != null) {
                        "从大图返回后弹层不见了"
                    }
                    // 行内「添加」要立刻变「已添加」，顶部计数同步 +1。
                    device.wait(Until.findObject(By.text("添加")), 2000)?.click()
                    Thread.sleep(400)
                    check(device.findObject(By.text("已添加 1 个")) != null) {
                        "点『添加』后顶部计数没变"
                    }
                    // 大图里的「添加到桌面」：先显示已添加，再自动回到列表并 +1。
                    device.wait(Until.findObject(By.desc("签到 · 大")), 2000)?.click()
                    Thread.sleep(500)
                    device.wait(Until.findObject(By.text("添加到桌面")), 2000)?.click()
                    Thread.sleep(1200)
                    check(device.findObject(By.text("桌面小组件")) != null) {
                        "大图添加后没有回到列表"
                    }
                    check(device.findObject(By.text("已添加 2 个")) != null) {
                        "大图添加后计数没有 +1"
                    }
                    // 点弹层本体（不可点的分组标题）不该把弹层当遮罩关掉。
                    device.wait(Until.findObject(By.text("签到")), 2000)?.click()
                    Thread.sleep(300)
                    check(device.findObject(By.text("桌面小组件")) != null) {
                        "点弹层内容把弹层关掉了"
                    }
                    val sheetClose = device.wait(Until.findObject(By.text("×")), 2_000)
                        ?: error("小组件弹层没有关闭按钮「×」")
                    sheetClose.click()
                    Thread.sleep(400)
                    val about = device.wait(Until.findObject(By.text("关于")), 2000)
                    about?.click()
                    Thread.sleep(500)
                    shot("me-about")
                }
                if (name == "building-location") {
                    assertBuildingLocation(device)
                }
                if (name == "shell-home-warning") {
                    waitText(device, "待处理提醒 · 共 3 项")
                }
                if (name == "home-warning-single" || name == "home-warning-multi") {
                    val slot = assertWarningSlot(device, name)
                    if (name == "home-warning-single") {
                        // 首页课表同时有「共 2 节」，它不属于这张警告槽。
                        val count = Pattern.compile("(?s).*共\\s*[0-9]+\\s*项.*")
                        check(findWarningCount(slot, count) == null) {
                            "单条未匹配不该出现「共 N 项」"
                        }
                    } else {
                        val count = Pattern.compile("(?s).*共\\s*3\\s*项.*")
                        val multi = findWarningCount(slot, count)
                            ?: error("多警告槽没有「共 3 项」")
                        multi.click()
                        device.wait(Until.findObject(By.textContains("待处理提醒")), 4_000)
                            ?: error("没有弹出待处理清单")
                        Thread.sleep(500)
                        shot("home-warning-sheet")
                    }
                }
            } finally {
                close()
            }
        }
    }

    @Test
    fun renderWidgetPreviews() {
        val lessons = listOf(
            WidgetLesson("程序设计基础", "SY-101", 8 * 60 + 30, 10 * 60 + 5, "08:30", "第 1-2 节"),
            WidgetLesson("大学物理", "BX-202", 14 * 60, 15 * 60 + 35, "14:00", "第 5-6 节"),
        )
        val now = 9 * 60
        val sign = WidgetSnapshotPlanner.build(
            WidgetSurface.SIGN, true, true, true, lessons, emptyMap(), now,
        )
        val plain = WidgetSnapshotPlanner.build(
            WidgetSurface.PLAIN, true, true, true, lessons, emptyMap(), now,
        )
        val weather = WidgetWeather.Info(18, 1, System.currentTimeMillis())
        paint("widget_preview_sign_2x2", 160, 160) { canvas, density, w, h ->
            SignPainter.draw(canvas, density, w, h, sign, false)
        }
        paint("widget_preview_sign_4x2", 320, 160) { canvas, density, w, h ->
            SignPainter.draw(canvas, density, w, h, sign, true)
        }
        paint("widget_preview_plain_2x2", 160, 160) { canvas, density, w, h ->
            PlainPainter.draw(canvas, density, w, h, plain, weather)
        }
        paint("widget_preview_plain_4x2", 320, 160) { canvas, density, w, h ->
            PlainPainter.draw(canvas, density, w, h, plain, weather)
        }
    }

    @Test
    fun pinPopulatedWidgets() {
        val ctx = target()
        SemesterCache(ctx).save(
            ParityFixture.semester,
            ParityFixture.TERM,
            ParityFixture.WEEK,
            System.currentTimeMillis(),
        )
        UiPreferences(ctx).maxWeek = ParityFixture.MAX_WEEK
        CredentialVault(ctx).save("demo", "demo-password")
        runBlocking {
            val store = AppStateStoreProvider.get(ctx)
            store.saveConfig(store.loadConfig().copy(dutyEnabled = true))
        }
        WidgetUpdater.requestImmediate(ctx, "PARITY")
        val device = device()
        show("home", dark = false)
        try {
            val providers = listOf(
                SignSmallWidgetProvider::class.java,
                PlainSmallWidgetProvider::class.java,
                SignMediumWidgetProvider::class.java,
                PlainMediumWidgetProvider::class.java,
            )
            val manager = AppWidgetManager.getInstance(ctx)
            val log = File(File(ctx.filesDir, "parity"), "pin.txt")
            log.parentFile?.mkdirs()
            for (provider in providers) {
                val accepted = manager.requestPinAppWidget(ComponentName(ctx, provider), null, null)
                log.appendText(provider.simpleName + " accepted=" + accepted + "\n")
                val add = device.wait(Until.findObject(By.text("添加")), 2500)
                    ?: device.wait(Until.findObject(By.textContains("Add")), 2500)
                if (add == null) {
                    device.dumpWindowHierarchy(File(log.parentFile, "pin-" + provider.simpleName + ".xml"))
                } else {
                    add.click()
                    Thread.sleep(700)
                }
            }
        } finally {
            close()
        }
        device.pressHome()
        Thread.sleep(1200)
        shot("widgets-home")
    }

    /**
     * 「欢迎回来」、两个输入框和登录按钮在四种状态下的纵向位置。
     * 账号框比的是 EditText 本身：空闲页的「账号」只是里面的占位文字，盒子比输入框矮一截。
     */
    private data class LoginAnchors(
        val titleTop: Int,
        val titleBottom: Int,
        val loginTop: Int,
        val loginBottom: Int,
        val passwordTop: Int,
        val passwordBottom: Int,
        val accountTop: Int,
        val accountBottom: Int,
    )

    /** 不滚动。滚动会把整页顶上去，四种状态就没法比在同一条基线上。 */
    private fun readLoginAnchors(device: UiDevice, name: String): LoginAnchors {
        val accountText = if (name == "login-entry") ACCOUNT_LABEL else "demo"
        exactText(device, accountText)
        exactText(device, PASSWORD_LABEL)
        val login = exactText(device, LOGIN_LABEL)
        val title = exactText(device, "欢迎回来")
        val fields = device.findObjects(By.clazz("android.widget.EditText"))
            .sortedBy { it.visibleBounds.top }
        check(fields.size == 2) { "$name 的输入框不是 2 个：${fields.size}" }
        val account = fields[0]
        val password = fields[1]
        return LoginAnchors(
            titleTop = title.visibleBounds.top,
            titleBottom = title.visibleBounds.bottom,
            loginTop = login.visibleBounds.top,
            loginBottom = login.visibleBounds.bottom,
            passwordTop = password.visibleBounds.top,
            passwordBottom = password.visibleBounds.bottom,
            accountTop = account.visibleBounds.top,
            accountBottom = account.visibleBounds.bottom,
        )
    }

    private fun exactText(device: UiDevice, text: String): UiObject2 {
        return device.wait(Until.findObject(By.text(text)), 5_000)
            ?: error("找不到「$text」")
    }

    private fun assertLoginAnchorsStable(saved: Map<String, LoginAnchors>) {
        val order = listOf("login-entry", "login-wrong", "login-rushi", "login-api")
        val rows = order.map { saved.getValue(it) }
        fun same(label: String, pick: (LoginAnchors) -> Int) {
            val values = rows.map(pick)
            val baseline = values.first()
            values.forEach { value ->
                check(abs(value - baseline) <= 2) {
                    "$label 在四个登录状态里上下不一致（最多 2px）：$order -> $values"
                }
            }
        }
        same("欢迎回来 top", LoginAnchors::titleTop)
        same("欢迎回来 bottom", LoginAnchors::titleBottom)
        same("登录 top", LoginAnchors::loginTop)
        same("登录 bottom", LoginAnchors::loginBottom)
        same("密码 top", LoginAnchors::passwordTop)
        same("密码 bottom", LoginAnchors::passwordBottom)
        same("账号 top", LoginAnchors::accountTop)
        same("账号 bottom", LoginAnchors::accountBottom)
    }

    /**
     * 登录三屏的节点核对。
     *
     * 空闲页上账号、密码、登录是三块分开的文案，没有常驻的官方验证入口。
     * 瑞数拦住时那颗按钮才出现。
     */
    private fun assertLoginNodes(device: UiDevice, name: String) {
        when (name) {
            "login-entry" -> {
                ensureVisible(device, ACCOUNT_LABEL, exact = true)
                ensureVisible(device, PASSWORD_LABEL, exact = true)
                ensureVisible(device, LOGIN_LABEL, exact = true)
                check(device.findObject(By.text(OFFICIAL_VERIFY)) == null) {
                    "login-entry 不该渲染「$OFFICIAL_VERIFY」"
                }
            }
            "login-rushi" -> {
                ensureVisible(device, OFFICIAL_VERIFY, exact = true)
            }
            "login-wrong" -> {
                ensureVisible(device, WRONG_COPY, exact = true)
                val hint = ensureVisible(device, WRONG_HINT, exact = false)
                val hintText = hint.text.orEmpty()
                check(!hintText.contains("学号") && !hintText.contains("教务")) {
                    "login-wrong 的错误文案还带着行话：$hintText"
                }
                check(device.findObject(By.text(OFFICIAL_VERIFY)) == null) {
                    "login-wrong 不该出现官方验证按钮"
                }
            }
        }
    }

    /** 教学楼位置：两段都在，已匹配楼没有箭头，也没有旧的「待定位」。 */
    private fun assertBuildingLocation(device: UiDevice) {
        waitText(device, "教学楼位置")
        waitText(device, "意外地点")
        waitText(device, "体育馆")
        waitText(device, "TY-101")
        waitText(device, "博学楼")
        waitText(device, "已自动匹配")
        waitText(device, "本学期已自动匹配教学楼")
        check(device.findObject(By.text("待定位")) == null) { "教学楼位置页不该出现「待定位」" }
        check(device.findObject(By.text("›")) == null) { "已匹配教学楼不该有点击箭头" }
    }

    /**
     * 右上角槽是固定 150×52 dp。文案节点可能只包住字，所以顺着父节点找这块槽。
     */
    private fun assertWarningSlot(device: UiDevice, name: String): UiObject2 {
        val label = device.findObject(By.textContains("去处理"))
            ?: error("$name 找不到右上角警告槽")
        val density = target().resources.displayMetrics.density
        val wantW = (150f * density).roundToInt()
        val wantH = (52f * density).roundToInt()
        var node: UiObject2? = label
        var matched = false
        val seen = ArrayList<String>()
        while (node != null) {
            val bounds = node.visibleBounds
            seen.add("${bounds.width()}x${bounds.height()}")
            if (abs(bounds.width() - wantW) <= 3 && abs(bounds.height() - wantH) <= 3) {
                matched = true
                break
            }
            node = node.parent
        }
        check(matched) {
            "$name 的警告槽不是 150×52dp（density=$density 期望 ${wantW}x${wantH}，实际 $seen）"
        }
        return checkNotNull(node)
    }

    // Compose may merge the count into the warning slot itself or expose a child.
    private fun findWarningCount(slot: UiObject2, pattern: Pattern): UiObject2? {
        if (slot.text?.let { pattern.matcher(it).matches() } == true) return slot
        return slot.findObject(By.text(pattern))
    }

    /** 真底栏的「我的」只出现在药丸上；页内标题不会写这三个字。 */
    private fun assertShellChrome(device: UiDevice, name: String) {
        waitText(device, "我的")
        if (name == "shell-home") {
            waitTextContains(device, "下午好")
        } else {
            waitText(device, "第 ${ParityFixture.WEEK} 周")
        }
    }

    /**
     * 滚到底之后，最下面那一节的课名和教师都要完整露在液态玻璃底栏上方。
     * 课名、教师都是这一节专有的，不会和上面的行认错。
     */
    private fun assertShellClearance(device: UiDevice, name: String) {
        val (course, teacher) = if (name == "shell-home") {
            HOME_BOTTOM_COURSE to HOME_BOTTOM_TEACHER
        } else {
            SCHEDULE_BOTTOM_COURSE to SCHEDULE_BOTTOM_TEACHER
        }
        val courseNode = lowestNode(device, course)
        val teacherNode = lowestNode(device, teacher)
        val barTop = bottomBarTop(device)
        for (node in listOf(courseNode, teacherNode)) {
            val bounds = node.visibleBounds
            check(bounds.top >= 0 && bounds.height() > 0) {
                "$name 的「${node.text}」没有画在屏幕里：$bounds"
            }
            check(bounds.bottom <= barTop) {
                "$name 的「${node.text}」伸进了底栏：bottom=${bounds.bottom} barTop=$barTop"
            }
        }
    }

    /** 底栏上沿。先拿药丸容器的顶，拿不到就退到页签文字的顶，并且不会落到文字下边。 */
    private fun bottomBarTop(device: UiDevice): Int {
        val tab = device.findObject(By.text("我的")) ?: error("找不到底栏")
        val textTop = tab.visibleBounds.top
        var barTop = textTop
        var node: UiObject2? = tab
        val maxBarHeight = device.displayHeight / 3
        while (node != null) {
            val parent = node.parent ?: break
            val bounds = parent.visibleBounds
            val aboveText = bounds.top in 0 until textTop
            val barSized = bounds.height() in 1..maxBarHeight &&
                bounds.width() > device.displayWidth / 2
            if (!aboveText || !barSized) break
            barTop = bounds.top
            node = parent
        }
        return barTop.coerceAtMost(textTop)
    }

    private fun lowestNode(device: UiDevice, text: String): UiObject2 {
        val exact = device.findObjects(By.text(text))
        val nodes = if (exact.isNotEmpty()) exact else device.findObjects(By.textContains(text))
        if (nodes.isEmpty()) error("找不到「$text」")
        return nodes.maxBy { node ->
            val bounds = node.visibleBounds
            if (bounds.height() <= 0) Int.MIN_VALUE else bounds.bottom
        }
    }

    private fun scrollToBottom(device: UiDevice) {
        val x = device.displayWidth / 2
        val from = (device.displayHeight * 0.82f).toInt()
        val to = (device.displayHeight * 0.28f).toInt()
        repeat(4) {
            device.swipe(x, from, x, to, 24)
            Thread.sleep(280)
        }
        device.waitForIdle()
    }

    private fun waitText(device: UiDevice, text: String): UiObject2 {
        return device.wait(Until.findObject(By.text(text)), 5_000)
            ?: error("找不到「$text」")
    }

    private fun waitTextContains(device: UiDevice, text: String): UiObject2 {
        return device.wait(Until.findObject(By.textContains(text)), 5_000)
            ?: error("找不到含「$text」的节点")
    }

    /** 节点在树里但还在屏幕外时，向上滑一屏再看一次。 */
    private fun ensureVisible(device: UiDevice, text: String, exact: Boolean): UiObject2 {
        val selector = if (exact) By.text(text) else By.textContains(text)
        var node = device.wait(Until.findObject(selector), 5_000)
            ?: error("找不到「$text」")
        if (!visible(device, node)) {
            val x = device.displayWidth / 2
            device.swipe(
                x,
                (device.displayHeight * 0.72f).toInt(),
                x,
                (device.displayHeight * 0.40f).toInt(),
                30,
            )
            device.waitForIdle()
            node = device.findObject(selector) ?: error("滚动后找不到「$text」")
        }
        check(visible(device, node)) { "「$text」没有完整落在屏幕里：${node.visibleBounds}" }
        return node
    }

    private fun visible(device: UiDevice, node: UiObject2): Boolean {
        val bounds = node.visibleBounds
        return bounds.width() > 0 &&
            bounds.height() > 0 &&
            bounds.left >= 0 &&
            bounds.top >= 0 &&
            bounds.right <= device.displayWidth &&
            bounds.bottom <= device.displayHeight
    }

    private fun paint(
        name: String,
        widthDp: Int,
        heightDp: Int,
        draw: (Canvas, Float, Float, Float) -> Unit,
    ) {
        val density = 3f
        val w = (widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), density, widthDp.toFloat(), heightDp.toFloat())
        writePng(name, bitmap)
        bitmap.recycle()
    }

    private fun shot(name: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val bitmap = automation.takeScreenshot() ?: error("截不到 $name")
        writePng(name, bitmap)
        bitmap.recycle()
    }

    private fun writePng(name: String, bitmap: Bitmap) {
        val dir = File(target().filesDir, "parity")
        dir.mkdirs()
        FileOutputStream(File(dir, "$shotPrefix$name.png")).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    /**
     * 把要看的那一屏画进应用自己的窗口。
     * 不另注册 Activity，安装包里就没有这扇调试门。
     *
     * 组合前先把色板切到这一遍的外观，避免深色场景首帧先按浅色画一遍再重组；
     * 之后 [ParityScreens] 里的 `AppThemeHost` 仍会按同一份解析结果下发并按需重组。
     */
    private fun show(screen: String, dark: Boolean) {
        val resolved = if (dark) ResolvedAppearance.DARK else ResolvedAppearance.LIGHT
        val activity = foreground()
        val latch = CountDownLatch(1)
        activity.runOnUiThread {
            Palettes.current = Palettes.of(resolved)
            val view = ComposeView(activity).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
                setContent { ParityScreens(screen, dark = dark) }
            }
            activity.setContentView(view)
            latch.countDown()
        }
        latch.await()
    }

    private fun foreground(): ComponentActivity {
        val ctx = target()
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
            ?: error("没有启动入口")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(launch)
        Thread.sleep(400)
        device().wait(Until.hasObject(By.pkg(ctx.packageName)), 8_000)
        val inst = InstrumentationRegistry.getInstrumentation()
        val found = arrayOfNulls<Activity>(1)
        val deadline = System.currentTimeMillis() + 8_000
        while (System.currentTimeMillis() < deadline && found[0] == null) {
            inst.runOnMainSync {
                found[0] = ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .firstOrNull()
            }
            if (found[0] == null) Thread.sleep(200)
        }
        return found[0] as? ComponentActivity ?: error("没有前台页面")
    }

    private fun close() {
        device().pressBack()
        device().waitForIdle()
    }

    private fun target() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun device(): UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
}
