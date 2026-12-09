package edu.swun.aci.signer

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.charset.Charset

/** 共享契约 fixture 读取入口（从工作目录向上定位 `tests/fixtures/contract`）。 */
object ContractFixtures {

    /** 双端共享契约目录。 */
    const val RELATIVE_DIR: String = "tests/fixtures/contract"

    private val UTF8: Charset = Charset.forName("UTF-8")

    private val json = Json { ignoreUnknownKeys = true }

    /** 从当前工作目录往上找契约目录；找不到说明构建环境不对，直接失败。 */
    fun directory(): File {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, RELATIVE_DIR)
            if (candidate.isDirectory) return candidate
            current = current.parentFile
        }
        throw IllegalStateException(
            "找不到共享契约目录 " + RELATIVE_DIR +
                "（工作目录=" + System.getProperty("user.dir") + "）。" +
                "双端契约必须读同一份文件，不允许在模块里复制副本。",
        )
    }

    fun load(name: String): JsonObject {
        val file = File(directory(), name)
        check(file.isFile) { "缺少契约文件：" + file.absolutePath }
        return json.parseToJsonElement(file.readText(UTF8)) as? JsonObject
            ?: throw IllegalStateException(name + " 的顶层必须是 JSON 对象")
    }

    /**
     * 安卓**自有**契约（#98）：教室级定位只发生在安卓侧，Python 仍走片区，
     * 两端不再对账，所以这份向量随模块走 test resources，而不是共享目录。
     */
    fun loadAndroid(name: String): JsonObject {
        val stream = ContractFixtures::class.java.getResourceAsStream("/contract/" + name)
            ?: throw IllegalStateException("缺少安卓自有契约文件：contract/" + name)
        val text = stream.bufferedReader(UTF8).use { it.readText() }
        return json.parseToJsonElement(text) as? JsonObject
            ?: throw IllegalStateException(name + " 的顶层必须是 JSON 对象")
    }
}

internal fun JsonObject.obj(key: String): JsonObject =
    this[key]?.let { it as? JsonObject ?: throw IllegalStateException("字段 " + key + " 必须是对象：" + it) }
        ?: throw IllegalStateException("缺少字段 " + key)

internal fun JsonObject.optObj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw IllegalStateException("缺少字符串字段 " + key)

internal fun JsonObject.optStr(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** 按字符串或数字/布尔裸文本读取字段（兼容 `ksjc`/`jsjc` 混用）。 */
internal fun JsonObject.text(key: String): String = when (val element = this[key]) {
    null, is JsonNull -> ""
    is JsonPrimitive -> element.content
    else -> element.toString()
}

internal fun JsonObject.int(key: String): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
        ?: throw IllegalStateException("缺少整数字段 " + key)

internal fun JsonObject.optInt(key: String): Int? =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull()

internal fun JsonObject.optDouble(key: String): Double? =
    (this[key] as? JsonPrimitive)?.content?.toDoubleOrNull()

internal fun JsonObject.double(key: String): Double =
    optDouble(key) ?: throw IllegalStateException("缺少浮点字段 " + key)

internal fun JsonObject.boolean(key: String): Boolean =
    (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
        ?: throw IllegalStateException("缺少布尔字段 " + key)

internal fun JsonObject.arr(key: String): JsonArray =
    this[key] as? JsonArray ?: throw IllegalStateException("缺少数组字段 " + key)

/** 委托给 [JsonPlain.toPlain]。 */
internal fun JsonElement.toPlainValue(): Any? = JsonPlain.toPlain(this)
