package edu.swun.aci.campus.ecard

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

internal class EcardBillFormatException(message: String) : IllegalArgumentException(message)

object EcardBillParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(rawJson: String): Result<List<EcardTransaction>> {
        if (rawJson.isBlank()) {
            return Result.failure(EcardBillFormatException("账单响应为空"))
        }
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }
            .getOrElse { return Result.failure(EcardBillFormatException("账单 JSON 解析失败")) }
        val billArray = root["bill"]?.let { runCatching { it.jsonArray }.getOrNull() }
            ?: return Result.failure(EcardBillFormatException("账单响应缺少 bill 字段"))

        // A known count requires every server row to have a valid amount; silently
        // dropping a broken row would turn corrupt data into false zero/partial totals.
        val items = billArray.map { element ->
            val obj = element as? JsonObject
                ?: return Result.failure(EcardBillFormatException("账单记录格式异常"))
            val amountRaw = obj.stringField("consumeAmount")
                ?: return Result.failure(EcardBillFormatException("账单缺少金额"))
            val amountFen = EcardBalanceHtmlParser.parseYuanToFen(amountRaw)
                ?: return Result.failure(EcardBillFormatException("账单金额格式异常"))
            EcardTransaction(
                area = obj.stringField("area").orEmpty().trim(),
                clientNo = obj.stringField("clientNo").orEmpty().trim(),
                consumeAmountFen = amountFen,
                consumeTime = obj.stringField("consumeTime").orEmpty().trim(),
                operateTypeName = obj.stringField("generalOperateTypeName").orEmpty().trim(),
                tradeBranchName = obj.stringField("tradeBranchName").orEmpty().trim(),
            )
        }
        return Result.success(items)
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
