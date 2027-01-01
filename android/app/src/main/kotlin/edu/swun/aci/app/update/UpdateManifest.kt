package edu.swun.aci.app.update

import edu.swun.aci.app.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Release 里的 `latest.json` 清单（#361）。
 *
 * 只保留比对与展示需要的字段；`minVersionCode` 本期内不参与拦截，解析时忽略。
 * [pageUrl] 缺省或不是 https 时退化到 Release 列表页，保证「去下载」永远有落点。
 */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val pageUrl: String,
    val apkUrl: String? = null,
    val mirrorApkUrls: List<String> = emptyList(),
    val sha256: String? = null,
    val apkSize: Long? = null,
) {
    /**
     * 按优先级返回所有合法 HTTPS 下载地址：
     * 优先 [mirrorApkUrls]，再追加 [apkUrl]，自动去重。
     */
    fun downloadCandidates(): List<String> {
        val result = LinkedHashSet<String>()
        for (url in mirrorApkUrls) {
            if (url.startsWith("https://")) result.add(url)
        }
        val primary = apkUrl
        if (primary != null && primary.startsWith("https://")) {
            result.add(primary)
        }
        return result.toList()
    }

    /** 是否具备应用内下载并校验安装的完整字段。 */
    fun supportsInAppInstall(): Boolean =
        downloadCandidates().isNotEmpty() && sha256?.matches(Regex("^[0-9a-fA-F]{64}$")) == true
}

/**
 * 清单解析：坏清单返回 null，绝不抛异常。
 *
 * 判据只认 `versionCode`（整数、正数）；`versionName` 缺失退成 `v<versionCode>`，
 * `notes` 缺失为空串，`pageUrl` 缺失 / 非 https 退到 [UpdateCheckDefaults.RELEASE_PAGE_URL]。
 * `apkUrl` / `mirrorApkUrls` 仅接受 `https://`；`sha256` 仅接受 64 位十六进制；
 * `apkSize` 仅接受正整数。不合法字段丢弃为 null / 跳过，不崩溃。
 */
object UpdateManifestParser {

    private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = false
    }

    fun encode(manifest: UpdateManifest): String = buildJsonObject {
        put("versionCode", manifest.versionCode)
        put("versionName", manifest.versionName)
        put("notes", manifest.notes)
        put("pageUrl", manifest.pageUrl)
        manifest.apkUrl?.let { put("apkUrl", it) }
        put("mirrorApkUrls", JsonArray(manifest.mirrorApkUrls.map(::JsonPrimitive)))
        manifest.sha256?.let { put("sha256", it) }
        manifest.apkSize?.let { put("apkSize", it) }
    }.toString()

    fun parse(raw: String?): UpdateManifest? {
        if (raw.isNullOrBlank()) return null
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val code = (obj["versionCode"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.intOrNull
                ?: return null
            if (code <= 0) return null
            val name = obj["versionName"]
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "v$code"
            val notes = obj["notes"]
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?.trim()
                .orEmpty()
            val pageUrl = obj["pageUrl"]
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?.trim()
                ?.takeIf { it.startsWith("https://") }
                ?: UpdateCheckDefaults.RELEASE_PAGE_URL
            val apkUrl = obj["apkUrl"]
                ?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                ?.trim()
                ?.takeIf { it.startsWith("https://") }
            val mirrorApkUrls = (obj["mirrorApkUrls"] as? JsonArray)
                ?.mapNotNull { element ->
                    (element as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.contentOrNull
                        ?.trim()
                        ?.takeIf { it.startsWith("https://") }
                }
                ?.distinct()
                .orEmpty()
            val sha256 = obj["sha256"]
                ?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
                ?.trim()
                ?.takeIf { SHA256_REGEX.matches(it) }
                ?.lowercase()
            val apkSize = (obj["apkSize"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.longOrNull
                ?.takeIf { it > 0L }
            UpdateManifest(
                versionCode = code,
                versionName = name,
                notes = notes,
                pageUrl = pageUrl,
                apkUrl = apkUrl,
                mirrorApkUrls = mirrorApkUrls,
                sha256 = sha256,
                apkSize = apkSize,
            )
        } catch (e: Exception) {
            null
        }
    }
}

/** 检查更新用到的固定地址、超时与 User-Agent。 */
object UpdateCheckDefaults {

    /** 公开仓库正式 Release 的固定清单地址。 */
    const val MANIFEST_URL =
        "https://github.com/a-RunShine/hehe-mingda/releases/latest/download/latest.json"

    /** 清单没给 `pageUrl` 时的落点。 */
    const val RELEASE_PAGE_URL =
        "https://github.com/a-RunShine/hehe-mingda/releases/latest"

    const val TIMEOUT_MS = 5000

    /** 响应体大小上限：清单只该几百字节，超过这个值视为异常响应。 */
    const val MAX_BODY_BYTES = 64 * 1024

    /** 临时网络 / 超时失败后重试前的等待间隔。 */
    const val RETRY_DELAY_MS = 500L

    /** 请求必须带明确 User-Agent；HTTP 头只允许 ASCII。 */
    fun userAgent(versionName: String = BuildConfig.VERSION_NAME): String =
        "hehe-mingda-android/$versionName (update check)"
}
