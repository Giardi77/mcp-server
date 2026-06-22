package net.portswigger.mcp.registry

import io.modelcontextprotocol.kotlin.sdk.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val resultJson = Json { encodeDefaults = true }

data class ToolExecutionResult(
    val data: JsonObject,
    val isError: Boolean = false,
    val countAnalytics: Boolean = true
) {
    fun toCallToolResult(): CallToolResult = CallToolResult(
        content = listOf(TextContent(resultJson.encodeToString(JsonObject.serializer(), data))),
        isError = isError
    )

    companion object {
        fun success(data: JsonObject): ToolExecutionResult = ToolExecutionResult(data = data)

        fun technicalFailure(message: String, code: String): ToolExecutionResult = ToolExecutionResult(
            data = buildJsonObject {
                put("error", message)
                put("code", code)
            },
            isError = true
        )

        fun policyDenial(code: String, reason: String, allowed: Boolean = false, countAnalytics: Boolean = true): ToolExecutionResult = ToolExecutionResult(
            data = buildJsonObject {
                put("allowed", allowed)
                put("code", code)
                put("reason", reason)
            },
            isError = false,
            countAnalytics = countAnalytics
        )
    }
}

fun jsonObjectOf(vararg pairs: Pair<String, JsonElement?>): JsonObject = JsonObject(
    pairs.associate { (key, value) -> key to (value ?: JsonNull) }
)

fun String.asJson() = JsonPrimitive(this)
fun Boolean.asJson() = JsonPrimitive(this)
fun Int.asJson() = JsonPrimitive(this)
fun Long.asJson() = JsonPrimitive(this)
