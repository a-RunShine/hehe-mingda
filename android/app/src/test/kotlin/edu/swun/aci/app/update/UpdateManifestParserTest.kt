package edu.swun.aci.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 清单解析的外部行为：好清单给出字段，坏清单降级为 null 或合理默认值，不抛异常。
 *
 * 红证明（CODING_STANDARDS 第 1 条）：[validManifestIsParsed] 是正向样本；
 * 如果解析实现永远返回 null，它必红。其余坏样本证明缺失 / 错类型不会炸。
 */
class UpdateManifestParserTest {

    private val validJson = """
        {
          "versionCode": 7,
          "versionName": "0.2.1",
          "notes": "修复深色模式对比度\n新增检查更新",
          "pageUrl": "https://github.com/a-RunShine/hehe-mingda/releases/tag/v0.2.1",
          "minVersionCode": 6
        }
    """.trimIndent()

    @Test
    fun validManifestIsParsed() {
        val manifest = UpdateManifestParser.parse(validJson)
        requireNotNull(manifest)
        assertEquals(7, manifest.versionCode)
        assertEquals("0.2.1", manifest.versionName)
        assertEquals("修复深色模式对比度\n新增检查更新", manifest.notes)
        assertEquals(
            "https://github.com/a-RunShine/hehe-mingda/releases/tag/v0.2.1",
            manifest.pageUrl,
        )
    }

    @Test
    fun blankOrNullBodyDegradesToNull() {
        assertNull(UpdateManifestParser.parse(null))
        assertNull(UpdateManifestParser.parse(""))
        assertNull(UpdateManifestParser.parse("   "))
    }

    @Test
    fun malformedJsonDegradesToNull() {
        assertNull(UpdateManifestParser.parse("{not json"))
        assertNull(UpdateManifestParser.parse("[]"))
    }

    @Test
    fun missingOrInvalidVersionCodeDegradesToNull() {
        assertNull(UpdateManifestParser.parse("""{"versionName":"0.2.1"}"""))
        assertNull(UpdateManifestParser.parse("""{"versionCode":"7","versionName":"0.2.1"}"""))
        assertNull(UpdateManifestParser.parse("""{"versionCode":0}"""))
        assertNull(UpdateManifestParser.parse("""{"versionCode":-1}"""))
    }

    @Test
    fun missingVersionNameFallsBackToVersionCode() {
        val manifest = requireNotNull(UpdateManifestParser.parse("""{"versionCode":7}"""))
        assertEquals("v7", manifest.versionName)
        assertEquals("", manifest.notes)
        assertEquals(UpdateCheckDefaults.RELEASE_PAGE_URL, manifest.pageUrl)
    }

    @Test
    fun nonHttpsPageUrlFallsBackToReleasePage() {
        val manifest = requireNotNull(
            UpdateManifestParser.parse(
                """{"versionCode":7,"versionName":"0.2.1","pageUrl":"javascript:alert(1)"}""",
            ),
        )
        assertEquals(UpdateCheckDefaults.RELEASE_PAGE_URL, manifest.pageUrl)
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val manifest = requireNotNull(
            UpdateManifestParser.parse(
                """{"versionCode":7,"versionName":"0.2.1","notes":"n","pageUrl":"https://x.test/r","extra":1}""",
            ),
        )
        assertEquals(7, manifest.versionCode)
    }
}
