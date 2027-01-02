package edu.swun.aci.app.update

import edu.swun.aci.app.ui.app.UiPreferences

/**
 * 检查更新的持久化：写进现有的轻量偏好容器（[UiPreferences]），不进签到配置。
 *
 * 这些记录不参与任何签到判定，丢了最多多查一次 / 多弹一次，因此不占用业务状态的
 * 损坏告警通道。
 */
class UiPreferencesUpdateCheckStore(
    private val prefs: UiPreferences,
) : UpdateCheckStore {

    override var lastCheckAtMillis: Long?
        get() = prefs.updateLastCheckAtMillis.takeIf { it > 0L }
        set(value) {
            prefs.updateLastCheckAtMillis = value ?: 0L
        }

    override var availableManifest: UpdateManifest?
        get() {
            val cached = prefs.updateAvailableManifestJson
            if (cached != null) {
                val parsed = UpdateManifestParser.parse(cached)
                if (cached.isNotBlank() && parsed == null) {
                    prefs.updateAvailableManifestJson = ""
                    prefs.updateLastCheckAtMillis = 0L
                }
                return parsed
            }
            // Previous builds stored display fields only. Keep that known version visible,
            // but invalidate the check time so the next foreground read fetches install metadata.
            val code = prefs.updateAvailableVersionCode
            val legacy = if (code > 0) UpdateManifest(
                versionCode = code,
                versionName = prefs.updateAvailableVersionName.ifBlank { "v$code" },
                notes = prefs.updateAvailableNotes,
                pageUrl = prefs.updateAvailablePageUrl
                    .takeIf { it.startsWith("https://") }
                    ?: UpdateCheckDefaults.RELEASE_PAGE_URL,
            ) else null
            prefs.updateAvailableManifestJson = legacy?.let(UpdateManifestParser::encode).orEmpty()
            if (legacy != null) prefs.updateLastCheckAtMillis = 0L
            return legacy
        }
        set(value) {
            prefs.updateAvailableManifestJson = value?.let(UpdateManifestParser::encode).orEmpty()
        }

    override var snoozedVersionCode: Int?
        get() = prefs.updateSnoozedVersionCode.takeIf { it > 0 }
        set(value) {
            prefs.updateSnoozedVersionCode = value ?: 0
        }

    override var snoozedAtMillis: Long?
        get() = prefs.updateSnoozedAtMillis.takeIf { it > 0L }
        set(value) {
            prefs.updateSnoozedAtMillis = value ?: 0L
        }
}
