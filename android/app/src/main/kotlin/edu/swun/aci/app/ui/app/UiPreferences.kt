package edu.swun.aci.app.ui.app

import android.content.Context
import android.content.SharedPreferences

/**
 * 界面层偏好：与 `signer_state/` 下的业务状态**分文件**存放。
 *
 * 为什么不塞进 ConfigEnvelope：那边是严格 schema（ignoreUnknownKeys=false），
 * 加一个「看过引导没有」的标志会逼着做一次配置迁移；而引导 / 主题 / 洞察开关
 * 丢了最多是多展示一次引导，不影响签到正确性，用 SharedPreferences 足够，
 * 也不占用业务状态的损坏告警通道。
 */
class UiPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** 是否已经完成过首登引导（勾选同意 + 走过登录入口）。 */
    var onboarded: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDED, value).apply()

    /** 当前学期总周数（首次从课表数据推断，可手动改）。 */
    var maxWeek: Int
        get() = prefs.getInt(KEY_MAX_WEEK, 20)
        set(value) = prefs.edit().putInt(KEY_MAX_WEEK, value).apply()

    /**
     * 已验证登录（VerifiedLogin）：当前账号至少完整通过过一次身份校验，
     * 并且当日快照和整学期课表都落盘了。
     *
     * 只看密文文件在不在会把「密码刚存上、课表还没拉到」放进空的首页；
     * 反过来，密文没保存成功也不该把这次已验证的登录作废（ADR-0011）。
     * 主动退出、换号、以及这一轮校验没通过时置 false。
     */
    var loginVerified: Boolean
        get() = prefs.getBoolean(KEY_LOGIN_VERIFIED, false)
        set(value) = prefs.edit().putBoolean(KEY_LOGIN_VERIFIED, value).apply()

    /** 已保存的账号（只用于界面回填，不是凭据；密码只在 CredentialVault）。 */
    var savedUsername: String
        get() = prefs.getString(KEY_USERNAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_USERNAME, value).apply()

    /** 年学费（元）：只用于「学费换算」的估算，默认值是演示假设，不是学校收费。 */
    var annualFee: Int
        get() = prefs.getInt(KEY_ANNUAL_FEE, 6000)
        set(value) = prefs.edit().putInt(KEY_ANNUAL_FEE, value).apply()

    /**
     * 教务返回的姓名与班级：**只给「我的」页身份条显示**。
     *
     * 落在这里而不是业务状态里，是因为它一个字节都不参与签到判定；
     * 而通知 / 日事件 / 运行日志 / 账本一律不接收这两个值 —— 那几条通道只吃
     * `RedactedSummary` 脱敏后的文本（`StudentProfileRedTeamTest` 守着这条线）。
     */
    var studentName: String
        get() = prefs.getString(KEY_STUDENT_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STUDENT_NAME, value).apply()

    var studentClass: String
        get() = prefs.getString(KEY_STUDENT_CLASS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_STUDENT_CLASS, value).apply()

    /**
     * 入学年份（教务 `user/info` 的 `xznjdm` / `xznj` 解析结果）。
     *
     * 0 / 缺键 = 还没取到；只用于过滤入学前的学期，不参与签到判定。
     */
    var admissionYear: Int?
        get() = prefs.getInt(KEY_ADMISSION_YEAR, 0).takeIf { it > 0 }
        set(value) {
            val editor = prefs.edit()
            if (value != null && value > 0) editor.putInt(KEY_ADMISSION_YEAR, value)
            else editor.remove(KEY_ADMISSION_YEAR)
            editor.apply()
        }

    /**
     * 学分汇总里用户自设的分类目标（JSON 字符串，键为学校 `kcxzmc` 原文）。
     * 缺失 / 空串 = 没有自设目标，回落到学校要求或只显示已修。
     */
    var creditTargets: String
        get() = prefs.getString(KEY_CREDIT_TARGETS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CREDIT_TARGETS, value).apply()

    /**
     * 外观设置：浅色 / 深色 / 跟随系统，默认跟随系统（#312）。
     *
     * 键值只认 [Appearance.wire] 的稳定字符串；缺失或非法（含老版本没这个键）
     * 一律回退 [Appearance.SYSTEM]，由 [Appearance.fromWire] 保证。
     */
    var appearance: Appearance
        get() = Appearance.fromWire(prefs.getString(KEY_APPEARANCE, null))
        set(value) = prefs.edit().putString(KEY_APPEARANCE, value.wire).apply()

    /**
     * 课表显示是否带周六、周日（「我的 · 课表配置」里的「显示周末」）。
     *
     * 关掉就是 5 列：原型 `daysOn()` 同一口径。它只影响显示，不影响签到判定。
     */
    var showWeekend: Boolean
        get() = prefs.getBoolean(KEY_SHOW_WEEKEND, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_WEEKEND, value).apply()

    /**
     * 课表是否隐藏非本周的淡化课程（「课表配置」与课表顶栏的快捷开关共用）。
     *
     * 默认显示；只影响课表页的显示，不参与签到判定。
     */
    var hideNonCurrentWeek: Boolean
        get() = prefs.getBoolean(KEY_HIDE_NON_CURRENT_WEEK, DEFAULT_HIDE_NON_CURRENT_WEEK)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_NON_CURRENT_WEEK, value).apply()

    /** 洞察统计天数（原型 `TCFG.days`，只在 5 / 7 两个口径里选）。 */
    var insightDays: Int
        get() = prefs.getInt(KEY_INSIGHT_DAYS, 7)
        set(value) = prefs.edit().putInt(KEY_INSIGHT_DAYS, value).apply()

    /**
     * 课程标签与学分的单门覆盖（原型 `TCFG.overrides`）。
     *
     * 存成 JSON 字符串：`{"高等数学（上）":{"type":"major","credits":4.5,"water":true}}`。
     * 没有覆盖的课一律走默认（类型按课名推断、学分取教务真实值），所以空串就是全默认。
     */
    var courseOverrides: String
        get() = prefs.getString(KEY_COURSE_OVERRIDES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_COURSE_OVERRIDES, value).apply()

    /**
     * 「出分后提醒我」关注的学期 id；空串 = 没关注。
     *
     * App 没有后台出分轮询，只持久化这一项，下次打开成绩页取到已公布成绩时提示一次。
     */
    var scoreReminderTermId: String
        get() = prefs.getString(KEY_SCORE_REMINDER_TERM_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SCORE_REMINDER_TERM_ID, value).apply()

    // 检查更新（#361）
    // 只影响「有没有新版本提示」，丢了最多多查一次，不影响签到；所以与业务状态分文件。

    /** 上次检查更新的时间（毫秒）；0 = 从没检查过。 */
    var updateLastCheckAtMillis: Long
        get() = prefs.getLong(KEY_UPDATE_LAST_CHECK_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_LAST_CHECK_AT, value).apply()

    /** 「以后再说」记录的版本与时间；0 = 没有记录。 */
    var updateSnoozedVersionCode: Int
        get() = prefs.getInt(KEY_UPDATE_SNOOZED_VERSION_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_UPDATE_SNOOZED_VERSION_CODE, value).apply()

    var updateSnoozedAtMillis: Long
        get() = prefs.getLong(KEY_UPDATE_SNOOZED_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_SNOOZED_AT, value).apply()

    /** 已发现的新版本清单（用于关于页角标；0 条版本 = 没有）。 */
    var updateAvailableVersionCode: Int
        get() = prefs.getInt(KEY_UPDATE_AVAILABLE_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_UPDATE_AVAILABLE_CODE, value).apply()

    var updateAvailableVersionName: String
        get() = prefs.getString(KEY_UPDATE_AVAILABLE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_AVAILABLE_NAME, value).apply()

    var updateAvailableNotes: String
        get() = prefs.getString(KEY_UPDATE_AVAILABLE_NOTES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_AVAILABLE_NOTES, value).apply()

    var updateAvailablePageUrl: String
        get() = prefs.getString(KEY_UPDATE_AVAILABLE_PAGE_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_UPDATE_AVAILABLE_PAGE_URL, value).apply()

    // null means a pre-migration cache; an empty string is an explicitly empty cache.
    var updateAvailableManifestJson: String?
        get() = prefs.getString(KEY_UPDATE_AVAILABLE_MANIFEST, null)
        set(value) = prefs.edit().putString(KEY_UPDATE_AVAILABLE_MANIFEST, value)
            .remove(KEY_UPDATE_AVAILABLE_CODE).remove(KEY_UPDATE_AVAILABLE_NAME)
            .remove(KEY_UPDATE_AVAILABLE_NOTES).remove(KEY_UPDATE_AVAILABLE_PAGE_URL).apply()

    /**
     * 空闲教室的收藏与最近使用（设备偏好，退出登录 / 换号时保留）。
     *
     * 存成 JSON 字符串：教室 + 整栋教学楼收藏、最多 5 条最近使用；每项都带校区。
     * 解析与模型在 `ui/campus/rooms/EmptyRoomsPreferences.kt`；损坏时回退空列表。
     */
    var emptyRoomsFavorites: String
        get() = prefs.getString(KEY_EMPTY_ROOMS_FAVORITES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_EMPTY_ROOMS_FAVORITES, value).apply()

    /** 退出登录时清掉身份位：学号、姓名、班级一起消失，不留半条身份。 */
    fun clearIdentity() {
        prefs.edit()
            .remove(KEY_USERNAME)
            .remove(KEY_STUDENT_NAME)
            .remove(KEY_STUDENT_CLASS)
            .remove(KEY_ADMISSION_YEAR)
            .apply()
    }

    companion object {
        /** 默认显示非本周课程（#53）。 */
        const val DEFAULT_HIDE_NON_CURRENT_WEEK: Boolean = false
        private const val FILE_NAME = "swun_ui_prefs"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_MAX_WEEK = "max_week"
        private const val KEY_USERNAME = "username"
        private const val KEY_LOGIN_VERIFIED = "login_verified"
        private const val KEY_ANNUAL_FEE = "annual_fee"
        private const val KEY_STUDENT_NAME = "student_name"
        private const val KEY_STUDENT_CLASS = "student_class"
        private const val KEY_ADMISSION_YEAR = "admission_year"
        private const val KEY_CREDIT_TARGETS = "credit_targets"
        private const val KEY_APPEARANCE = "appearance"
        private const val KEY_SHOW_WEEKEND = "show_weekend"
        private const val KEY_HIDE_NON_CURRENT_WEEK = "hide_non_current_week"
        private const val KEY_INSIGHT_DAYS = "insight_days"
        private const val KEY_COURSE_OVERRIDES = "course_overrides"
        private const val KEY_SCORE_REMINDER_TERM_ID = "score_reminder_term_id"
        private const val KEY_UPDATE_LAST_CHECK_AT = "update_last_check_at"
        private const val KEY_UPDATE_SNOOZED_VERSION_CODE = "update_snoozed_version_code"
        private const val KEY_UPDATE_SNOOZED_AT = "update_snoozed_at"
        private const val KEY_UPDATE_AVAILABLE_MANIFEST = "update_available_manifest_v2"
        private const val KEY_UPDATE_AVAILABLE_CODE = "update_available_code"
        private const val KEY_UPDATE_AVAILABLE_NAME = "update_available_name"
        private const val KEY_UPDATE_AVAILABLE_NOTES = "update_available_notes"
        private const val KEY_UPDATE_AVAILABLE_PAGE_URL = "update_available_page_url"
        private const val KEY_EMPTY_ROOMS_FAVORITES = "empty_rooms_favorites"
    }
}
