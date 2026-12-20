package edu.swun.aci.campus.ecard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

object EcardMenuParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(rawJson: String): List<EcardMenuEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val list = root["list"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?: return emptyList()
        return list.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj.stringField("id").orEmpty()
            val name = obj.stringField("name").orEmpty()
            val url = obj.stringField("url")?.trim().orEmpty()
            if (url.isEmpty()) return@mapNotNull null
            EcardMenuEntry(id = id, name = name, url = url)
        }
    }

    fun findBalanceEntry(entries: List<EcardMenuEntry>): EcardMenuEntry? =
        entries.firstOrNull { it.url.contains("menu=data") }

    fun findBillEntry(entries: List<EcardMenuEntry>): EcardMenuEntry? =
        entries.firstOrNull { it.url.contains("menu=bill") }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
