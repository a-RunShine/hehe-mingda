package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.app.BuildConfig
import edu.swun.aci.app.ui.app.UiPreferences
import edu.swun.aci.campus.ecard.EcardPaymentCode
import edu.swun.aci.campus.ecard.EcardReader
import edu.swun.aci.campus.ecard.EcardSummary
import edu.swun.aci.campus.ecard.EcardTransaction
import edu.swun.aci.signer.CourseMeta
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SemesterSchedule
import java.io.File

/**
 * debug 构建专用的演示课表写入器（verify-mingda「已登录课表」演示夹具）。
 *
 * 目的：让模拟器验证能确定性地进入已登录壳层、课表周网格和导航动效，不需要真实学校凭据。
 * 边界：这里写入的全是合成数据，**不代表真实登录 / 联网 / 签到**：
 * - 不写 CredentialVault、不连教务、不写签到状态；
 * - 不碰 SignerConfig（默认 dutyEnabled=false，不会拉起自动值守前台服务与闹钟）；
 * - 功能引导 pending 由 MainActivity 启动壳清理（FunctionGuideStore 只允许启动壳与引导模块持有）。
 *
 * release 源码集有同包同名的空实现（`seed` 返回 false），因此正式安装包不包含
 * 任何演示课表常量；`tests/test_android_debug_demo_seed.py` 守门钉住这条源码集拆分。
 */
object DebugScheduleSeed {

    const val DEMO_TERM: String = "2026-2027学年 第1学期（演示）"
    const val DEMO_WEEK: Int = 12
    const val DEMO_USERNAME: String = "20230001"
    const val DEMO_STUDENT_NAME: String = "演示同学"
    const val DEMO_STUDENT_CLASS: String = "演示班级"
    const val DEMO_MAX_WEEK: Int = 20

    /** 写入演示数据；成功返回 true。仅 debug 构建可执行。 */
    fun seed(context: Context): Boolean {
        if (!BuildConfig.DEBUG) return false
        val app = context.applicationContext
        val now = System.currentTimeMillis()

        val prefs = UiPreferences(app)
        prefs.onboarded = true
        prefs.loginVerified = true
        prefs.savedUsername = DEMO_USERNAME
        prefs.studentName = DEMO_STUDENT_NAME
        prefs.studentClass = DEMO_STUDENT_CLASS
        prefs.maxWeek = DEMO_MAX_WEEK

        val schedule = demoSchedule()
        SemesterCache(app).save(
            schedule = schedule,
            term = DEMO_TERM,
            week = DEMO_WEEK,
            nowEpochMillis = now,
            teacherEnrichmentAttempted = true,
        )

        val metaStore = CourseMetaStore(
            File(app.filesDir, DataStoreStateStore.DIR_NAME).resolve(CourseMetaStore.FILE_NAME),
        )
        metaStore.save(DEMO_TERM, demoCourseMeta(), now)
        return true
    }

    @Volatile
    private var pendingEcardDemo: Boolean = false

    /** 注入一卡通与付款码内存演示态（仅 debug，不写盘、不连网）。 */
    fun seedEcard(reader: EcardReader) {
        if (!BuildConfig.DEBUG) return
        pendingEcardDemo = true
        applyEcardDemo(reader)
    }

    /** `recreate()` 后的新 Activity 实例补注内存演示态。 */
    fun applyPendingEcard(reader: EcardReader) {
        if (!BuildConfig.DEBUG || !pendingEcardDemo) return
        applyEcardDemo(reader)
    }

    private fun applyEcardDemo(reader: EcardReader) {
        val now = System.currentTimeMillis()
        reader.seedDemo(
            summary = EcardSummary(
                balanceFen = 12850L,
                fetchedAtMillis = now,
                statusText = "正常",
            ),
            transactions = listOf(
                EcardTransaction(
                    area = "演示食堂",
                    clientNo = "101",
                    consumeAmountFen = 1450L,
                    consumeTime = "12:15",
                    operateTypeName = "消费",
                    tradeBranchName = "演示窗口",
                ),
            ),
            paymentCode = EcardPaymentCode(
                code = "0000000000000000000001",
                fetchedAtMillis = now,
                expiresAtMillis = now + EcardPaymentCode.TTL_MILLIS,
                isDemo = true,
            ),
        )
    }

    /** 合成课表：周一到周日每天都有课，教室全部用内置楼栋前缀，整学期扫描 0 个未匹配地点。 */
    internal fun demoSchedule(): SemesterSchedule = SemesterSchedule(
        theorySchedule = listOf(
            demoCourse("演示课 · 高等数学", "DEMO-MATH", "BX-202", skxq = 1, ksjc = "1", jsjc = "2", kssj = "08:30", jssj = "10:05"),
            demoCourse("演示课 · 线性代数", "DEMO-LIN", "M-305", skxq = 1, ksjc = "7", jsjc = "8", kssj = "15:55", jssj = "17:30"),
            demoCourse("演示课 · 大学英语", "DEMO-ENG", "H-110", skxq = 2, ksjc = "3", jsjc = "4", kssj = "10:25", jssj = "12:00"),
            demoCourse("演示课 · 程序设计基础", "DEMO-CS", "SY-101", skxq = 3, ksjc = "1", jsjc = "2", kssj = "08:30", jssj = "10:05"),
            demoCourse("演示课 · 大学物理", "DEMO-PHY", "BX-202", skxq = 3, ksjc = "5", jsjc = "6", kssj = "14:00", jssj = "15:35"),
            demoCourse("演示课 · 体育", "DEMO-PE", "M-305", skxq = 4, ksjc = "3", jsjc = "4", kssj = "10:25", jssj = "12:00"),
            demoCourse("演示课 · 形势与政策", "DEMO-POL", "H-110", skxq = 5, ksjc = "1", jsjc = "2", kssj = "08:30", jssj = "10:05"),
            demoCourse("演示课 · 实验物理", "DEMO-LAB", "BX-202", skxq = 5, ksjc = "11", jsjc = "11", kssj = "20:40", jssj = "21:25"),
            demoCourse("演示课 · 艺术鉴赏", "DEMO-ART", "SY-101", skxq = 6, ksjc = "9", jsjc = "10", kssj = "19:00", jssj = "20:35"),
            demoCourse("演示课 · 劳动教育", "DEMO-WORK", "H-110", skxq = 7, ksjc = "3", jsjc = "4", kssj = "10:25", jssj = "12:00"),
        ),
    )

    private fun demoCourse(
        name: String,
        code: String,
        room: String,
        skxq: Int,
        ksjc: String,
        jsjc: String,
        kssj: String,
        jssj: String,
    ): CourseScheduleItem = CourseScheduleItem(
        kcm = name,
        kch = code,
        jasmc = room,
        skxq = skxq,
        ksjc = ksjc,
        jsjc = jsjc,
        kssj = kssj,
        jssj = jssj,
        zcmc = "1-20周",
        jsxm = "演示教师",
    )

    private fun demoCourseMeta(): List<CourseMeta> = listOf(
        CourseMeta(kch = "DEMO-MATH", kcm = "演示课 · 高等数学", credits = 4.0, hours = 64),
        CourseMeta(kch = "DEMO-LIN", kcm = "演示课 · 线性代数", credits = 3.0, hours = 48),
        CourseMeta(kch = "DEMO-ENG", kcm = "演示课 · 大学英语", credits = 3.0, hours = 48),
        CourseMeta(kch = "DEMO-CS", kcm = "演示课 · 程序设计基础", credits = 3.0, hours = 48),
        CourseMeta(kch = "DEMO-PHY", kcm = "演示课 · 大学物理", credits = 3.0, hours = 48),
        CourseMeta(kch = "DEMO-PE", kcm = "演示课 · 体育", credits = 1.0, hours = 32),
        CourseMeta(kch = "DEMO-POL", kcm = "演示课 · 形势与政策", credits = 2.0, hours = 32),
        CourseMeta(kch = "DEMO-LAB", kcm = "演示课 · 实验物理", credits = 1.0, hours = 16),
        CourseMeta(kch = "DEMO-ART", kcm = "演示课 · 艺术鉴赏", credits = 2.0, hours = 32),
        CourseMeta(kch = "DEMO-WORK", kcm = "演示课 · 劳动教育", credits = 1.0, hours = 16),
    )
}
