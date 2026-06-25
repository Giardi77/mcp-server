package net.portswigger.mcp.tools

import burp.api.montoya.MontoyaApi
import burp.api.montoya.core.BurpSuiteEdition
import burp.api.montoya.burpsuite.TaskExecutionEngine.TaskExecutionEngineState.PAUSED
import burp.api.montoya.burpsuite.TaskExecutionEngine.TaskExecutionEngineState.RUNNING
import burp.api.montoya.collaborator.InteractionFilter
import burp.api.montoya.http.HttpService
import burp.api.montoya.http.HttpMode
import burp.api.montoya.http.message.HttpHeader
import burp.api.montoya.http.message.requests.HttpRequest
import io.modelcontextprotocol.kotlin.sdk.Tool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.registry.ToolExecutionResult
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.registry.asJson
import net.portswigger.mcp.registry.jsonObjectOf
import net.portswigger.mcp.schema.asInputSchema
import net.portswigger.mcp.schema.toSerializableForm
import net.portswigger.mcp.security.DataAccessSecurity
import net.portswigger.mcp.security.DataAccessType
import net.portswigger.mcp.security.HttpRequestSecurity
import net.portswigger.mcp.security.filterConfigCredentials
import java.awt.Frame
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import javax.swing.JTextArea
import kotlin.reflect.KClass

private val toolsJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

private suspend fun checkDataAccessOrDeny(
    accessType: DataAccessType, config: McpConfig, api: MontoyaApi, logMessage: String
): Boolean {
    val allowed = DataAccessSecurity.checkDataAccessPermission(accessType, config)
    if (!allowed) {
        api.logging().logToOutput("MCP $logMessage access denied")
    }
    return allowed
}

private fun buildHttp2HeaderList(
    pseudoHeaders: Map<String, String>, headers: Map<String, String>
): List<HttpHeader> {
    val orderedPseudoHeaderNames = listOf(":scheme", ":method", ":path", ":authority")

    val orderedPseudoHeaders = linkedMapOf<String, String>()
    orderedPseudoHeaderNames.forEach { name ->
        val value = pseudoHeaders[name.removePrefix(":")] ?: pseudoHeaders[name]
        if (value != null) {
            orderedPseudoHeaders[name] = value
        }
    }

    pseudoHeaders.forEach { (key, value) ->
        val headerName = if (key.startsWith(":")) key else ":$key"
        if (headerName !in orderedPseudoHeaders) {
            orderedPseudoHeaders[headerName] = value
        }
    }

    return buildList {
        orderedPseudoHeaders.forEach { (key, value) -> add(HttpHeader.httpHeader(key, value)) }
        headers.forEach { (key, value) -> add(HttpHeader.httpHeader(key.lowercase(), value)) }
    }
}

/**
 * Normalizes HTTP request line endings from MCP clients.
 *
 * MCP clients (e.g. Claude Code) often emit `\r\n` as the 4-character literal
 * sequence backslash-r-backslash-n in JSON tool parameters rather than actual
 * CR (0x0D) + LF (0x0A) bytes. The resulting text parses as a single line,
 * which strict servers (e.g. Apache-Coyote) reject with 400 Bad Request and
 * which Burp/Montoya may "repair" by injecting headers after the body
 * separator.
 *
 * Normalization is applied only to the request prelude (request line and
 * headers, up to and including the first blank line). The body is preserved
 * verbatim so that legitimate escape sequences in bodies — e.g. `\n` inside a
 * JSON string literal — and binary payloads remain byte-exact. If no blank
 * line is present, the entire content is treated as prelude.
 */
internal fun normalizeHttpContent(content: String): String {
    val preludeEnd = findPreludeEnd(content) ?: content.length
    return normalizePrelude(content.substring(0, preludeEnd)) + content.substring(preludeEnd)
}

private val BLANK_LINE_MARKERS = listOf(
    "\r\n\r\n",
    "\n\n",
    "\\r\\n\\r\\n",
    "\\n\\n",
)

private fun findPreludeEnd(content: String): Int? {
    return BLANK_LINE_MARKERS
        .mapNotNull { marker -> content.indexOf(marker).takeIf { it >= 0 }?.let { it + marker.length } }
        .minOrNull()
}

private fun normalizePrelude(prelude: String): String = prelude
    .replace("\\r\\n", "\n")
    .replace("\\n", "\n")
    .replace("\\r", "")
    .replace("\r", "")
    .replace("\n", "\r\n")

fun ToolRegistry.registerCoreTools(api: MontoyaApi, config: McpConfig) {
    coreTool<SendHttp1Request>("Output: {response:string|null}; denial: {allowed:false, code, reason}") {
        val allowed = runBlocking {
            HttpRequestSecurity.checkHttpRequestPermission(targetHostname, targetPort, config, content, api)
        }
        if (!allowed) {
            api.logging().logToOutput("MCP HTTP request denied: $targetHostname:$targetPort")
            return@coreTool ToolExecutionResult.policyDenial("permission_denied", "Send HTTP request denied by Burp Suite")
        }

        api.logging().logToOutput("MCP HTTP/1.1 request: $targetHostname:$targetPort")
        val request = HttpRequest.httpRequest(toMontoyaService(), normalizeHttpContent(content))
        val response = api.http().sendRequest(request)
        ToolExecutionResult.success(jsonObjectOf("response" to (response?.toString()?.asJson() ?: JsonNull)))
    }

    coreTool<SendHttp2Request>("Output: {response:string|null}; denial: {allowed:false, code, reason}") {
        val http2RequestDisplay = buildString {
            pseudoHeaders.forEach { (key, value) -> appendLine("${if (key.startsWith(":")) key else ":$key"}: $value") }
            headers.forEach { (key, value) -> appendLine("$key: $value") }
            if (requestBody.isNotBlank()) {
                appendLine()
                append(requestBody)
            }
        }
        val allowed = runBlocking {
            HttpRequestSecurity.checkHttpRequestPermission(targetHostname, targetPort, config, http2RequestDisplay, api)
        }
        if (!allowed) {
            api.logging().logToOutput("MCP HTTP request denied: $targetHostname:$targetPort")
            return@coreTool ToolExecutionResult.policyDenial("permission_denied", "Send HTTP request denied by Burp Suite")
        }

        api.logging().logToOutput("MCP HTTP/2 request: $targetHostname:$targetPort")
        val request = HttpRequest.http2Request(toMontoyaService(), buildHttp2HeaderList(pseudoHeaders, headers), requestBody)
        val response = api.http().sendRequest(request, HttpMode.HTTP_2)
        ToolExecutionResult.success(jsonObjectOf("response" to (response?.toString()?.asJson() ?: JsonNull)))
    }

    coreTool<CreateRepeaterTab>("Output: {created:boolean}") {
        api.repeater().sendToRepeater(HttpRequest.httpRequest(toMontoyaService(), normalizeHttpContent(content)), tabName)
        ToolExecutionResult.success(jsonObjectOf("created" to true.asJson()))
    }

    coreTool<CreateRepeaterTabHttp2>("Output: {created:boolean}") {
        val request = HttpRequest.http2Request(toMontoyaService(), buildHttp2HeaderList(pseudoHeaders, headers), requestBody)
        api.repeater().sendToRepeater(request, tabName)
        ToolExecutionResult.success(jsonObjectOf("created" to true.asJson()))
    }

    coreTool<SendToIntruder>("Output: {sent:boolean}") {
        api.intruder().sendToIntruder(HttpRequest.httpRequest(toMontoyaService(), normalizeHttpContent(content)), tabName)
        ToolExecutionResult.success(jsonObjectOf("sent" to true.asJson()))
    }

    coreTool<UrlEncode>("Output: {encoded:string}") {
        ToolExecutionResult.success(jsonObjectOf("encoded" to api.utilities().urlUtils().encode(content).asJson()))
    }

    coreTool<UrlDecode>("Output: {decoded:string}") {
        ToolExecutionResult.success(jsonObjectOf("decoded" to api.utilities().urlUtils().decode(content).asJson()))
    }

    coreTool<Base64Encode>("Output: {encoded:string}") {
        ToolExecutionResult.success(jsonObjectOf("encoded" to api.utilities().base64Utils().encodeToString(content).asJson()))
    }

    coreTool<Base64Decode>("Output: {decoded:string}") {
        ToolExecutionResult.success(jsonObjectOf("decoded" to api.utilities().base64Utils().decode(content).toString().asJson()))
    }

    coreTool<GenerateRandomString>("Output: {value:string}") {
        ToolExecutionResult.success(jsonObjectOf("value" to api.utilities().randomUtils().randomString(length, characterSet).asJson()))
    }

    namedCoreTool("output_project_options", "Output: {json:string}") {
        val json = api.burpSuite().exportProjectOptionsAsJson()
        ToolExecutionResult.success(jsonObjectOf("json" to (if (config.filterConfigCredentials) filterConfigCredentials(json) else json).asJson()))
    }

    namedCoreTool("output_user_options", "Output: {json:string}") {
        val json = api.burpSuite().exportUserOptionsAsJson()
        ToolExecutionResult.success(jsonObjectOf("json" to (if (config.filterConfigCredentials) filterConfigCredentials(json) else json).asJson()))
    }

    coreTool<SetProjectOptions>("Output: {applied:boolean}; denial: {allowed:false, code, reason}") {
        if (!config.configEditingTooling) {
            return@coreTool ToolExecutionResult.policyDenial("config_editing_disabled", "User has disabled configuration editing.")
        }
        api.logging().logToOutput("Setting project-level configuration: $json")
        api.burpSuite().importProjectOptionsFromJson(json)
        ToolExecutionResult.success(jsonObjectOf("applied" to true.asJson()))
    }

    coreTool<SetUserOptions>("Output: {applied:boolean}; denial: {allowed:false, code, reason}") {
        if (!config.configEditingTooling) {
            return@coreTool ToolExecutionResult.policyDenial("config_editing_disabled", "User has disabled configuration editing.")
        }
        api.logging().logToOutput("Setting user-level configuration: $json")
        api.burpSuite().importUserOptionsFromJson(json)
        ToolExecutionResult.success(jsonObjectOf("applied" to true.asJson()))
    }

    if (api.burpSuite().version().edition() == BurpSuiteEdition.PROFESSIONAL) {
        coreTool<GetScannerIssues>("Output page: {items,count,offset,returned,total,hasMore,warnings?}") {
            paginate(api.siteMap().issues().map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
        }

        val collaboratorClient by lazy { api.collaborator().createClient() }

        coreTool<GenerateCollaboratorPayload>("Output: {payload:string, payloadId:string, server:string}") {
            api.logging().logToOutput("MCP generating Collaborator payload${customData?.let { " with custom data" } ?: ""}")
            val payload = if (customData != null) collaboratorClient.generatePayload(customData) else collaboratorClient.generatePayload()
            val server = collaboratorClient.server()
            ToolExecutionResult.success(buildJsonObject {
                put("payload", payload.toString())
                put("payloadId", payload.id().toString())
                put("server", server.address())
            })
        }

        coreTool<GetCollaboratorInteractions>("Output: {interactions:array}") {
            api.logging().logToOutput("MCP polling Collaborator interactions${payloadId?.let { " for payload: $it" } ?: ""}")
            val interactions = if (payloadId != null) {
                collaboratorClient.getInteractions(InteractionFilter.interactionIdFilter(payloadId))
            } else {
                collaboratorClient.getAllInteractions()
            }
            ToolExecutionResult.success(jsonObjectOf("interactions" to toolsJson.encodeToJsonElement(interactions.map { it.toSerializableForm() })))
        }
    }

    coreTool<GetProxyHttpHistory>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; denial: {allowed:false, code, reason}") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.HTTP_HISTORY, config, api, "HTTP history") }) {
            return@coreTool dataAccessDenied("HTTP history")
        }
        paginate(api.proxy().history().map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<GetProxyHttpHistoryRegex>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; invalid regex is error") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.HTTP_HISTORY, config, api, "HTTP history") }) {
            return@coreTool dataAccessDenied("HTTP history")
        }
        val compiledRegex = compileRegexOrError(regex) ?: return@coreTool invalidRegex()
        paginate(api.proxy().history { it.contains(compiledRegex) }.map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<GetOrganizerItems>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; denial: {allowed:false, code, reason}") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.ORGANIZER, config, api, "Organizer") }) {
            return@coreTool dataAccessDenied("Organizer access")
        }
        paginate(api.organizer().items().map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<GetOrganizerItemsRegex>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; invalid regex is error") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.ORGANIZER, config, api, "Organizer") }) {
            return@coreTool dataAccessDenied("Organizer access")
        }
        val compiledRegex = compileRegexOrError(regex) ?: return@coreTool invalidRegex()
        paginate(api.organizer().items { it.contains(compiledRegex) }.map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<GetProxyWebsocketHistory>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; denial: {allowed:false, code, reason}") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.WEBSOCKET_HISTORY, config, api, "WebSocket history") }) {
            return@coreTool dataAccessDenied("WebSocket history")
        }
        paginate(api.proxy().webSocketHistory().map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<GetProxyWebsocketHistoryRegex>("Output page: {items,count,offset,returned,total,hasMore,warnings?}; invalid regex is error") {
        if (!runBlocking { checkDataAccessOrDeny(DataAccessType.WEBSOCKET_HISTORY, config, api, "WebSocket history") }) {
            return@coreTool dataAccessDenied("WebSocket history")
        }
        val compiledRegex = compileRegexOrError(regex) ?: return@coreTool invalidRegex()
        paginate(api.proxy().webSocketHistory { it.contains(compiledRegex) }.map { toolsJson.encodeToJsonElement(it.toSerializableForm()) }, count, offset, config)
    }

    coreTool<SetTaskExecutionEngineState>("Output: {running:boolean}") {
        api.burpSuite().taskExecutionEngine().state = if (running) RUNNING else PAUSED
        ToolExecutionResult.success(jsonObjectOf("running" to running.asJson()))
    }

    coreTool<SetProxyInterceptState>("Output: {intercepting:boolean}") {
        if (intercepting) api.proxy().enableIntercept() else api.proxy().disableIntercept()
        ToolExecutionResult.success(jsonObjectOf("intercepting" to intercepting.asJson()))
    }

    namedCoreTool("get_active_editor_contents", "Output: {available:boolean, text:string|null}") {
        val editor = getActiveEditor(api)
        ToolExecutionResult.success(jsonObjectOf("available" to (editor != null).asJson(), "text" to (editor?.text?.asJson() ?: JsonNull)))
    }

    coreTool<SetActiveEditorContents>("Output: {updated:boolean, code?, reason?}") {
        val editor = getActiveEditor(api) ?: return@coreTool ToolExecutionResult.success(buildJsonObject {
            put("updated", false)
            put("code", "no_active_editor")
            put("reason", "No active editor")
        })
        if (!editor.isEditable) {
            return@coreTool ToolExecutionResult.success(buildJsonObject {
                put("updated", false)
                put("code", "editor_not_editable")
                put("reason", "Current editor is not editable")
            })
        }
        editor.text = text
        ToolExecutionResult.success(jsonObjectOf("updated" to true.asJson()))
    }
}

@OptIn(InternalSerializationApi::class)
private inline fun <reified I : Any> ToolRegistry.coreTool(
    description: String,
    crossinline execute: suspend I.() -> ToolExecutionResult
) {
    val toolName = I::class.simpleName?.toLowerSnakeCase() ?: error("Couldn't find name for ${I::class}")
    val input = I::class.asInputSchema()
    registerCoreTool(toolName, description, input, input.toJsonSchema()) { arguments ->
        val decoded = toolsJson.decodeFromJsonElement(I::class.serializer(), arguments)
        execute(decoded)
    }
}

private fun ToolRegistry.namedCoreTool(
    name: String,
    description: String,
    execute: suspend () -> ToolExecutionResult
) {
    registerCoreTool(name, description, Tool.Input(), Tool.Input().toJsonSchema()) { execute() }
}

private fun Tool.Input.toJsonSchema(): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", properties ?: JsonObject(emptyMap()))
    put("required", JsonArray((required ?: emptyList()).map { JsonPrimitive(it) }))
}

private fun paginate(items: List<JsonElement>, requestedCount: Int, offset: Int, config: McpConfig): ToolExecutionResult {
    if (offset < 0) return ToolExecutionResult.technicalFailure("Invalid pagination offset", "invalid_pagination")
    if (requestedCount <= 0) return ToolExecutionResult.technicalFailure("Invalid pagination count", "invalid_pagination")
    val maxPageSize = config.maxPageSize.coerceAtLeast(1)
    val effectiveCount = requestedCount.coerceAtMost(maxPageSize)
    val total = items.size
    val page = if (offset >= total) emptyList() else items.drop(offset).take(effectiveCount)
    return ToolExecutionResult.success(buildJsonObject {
        put("items", JsonArray(page))
        put("count", effectiveCount)
        put("offset", offset)
        put("returned", page.size)
        put("total", total)
        put("hasMore", offset + page.size < total)
        if (requestedCount > maxPageSize) {
            put("warnings", buildJsonArray {
                add(buildJsonObject {
                    put("code", "max_page_size_exceeded")
                    put("message", "Requested count exceeded maxPageSize")
                })
            })
        }
    })
}

private fun compileRegexOrError(regex: String): Pattern? = try {
    Pattern.compile(regex)
} catch (_: PatternSyntaxException) {
    null
}

private fun invalidRegex(): ToolExecutionResult = ToolExecutionResult.technicalFailure("Invalid regex", "invalid_regex")

private fun dataAccessDenied(resourceName: String): ToolExecutionResult =
    ToolExecutionResult.policyDenial("data_access_denied", "$resourceName access denied by Burp Suite")

fun getActiveEditor(api: MontoyaApi): JTextArea? {
    val frame = api.userInterface().swingUtils().suiteFrame()
    val focusOwner = frame.focusOwner ?: return null

    return when {
        focusOwner is JTextArea -> focusOwner
        focusOwner.parent is JTextArea -> focusOwner.parent as JTextArea
        focusOwner.parent?.parent is JTextArea -> focusOwner.parent.parent as JTextArea
        else -> Frame.getFrames().asSequence()
            .flatMap { it.allComponents().asSequence() }
            .filterIsInstance<JTextArea>()
            .firstOrNull { it.hasFocus() || it.isFocusOwner }
    }
}

private fun java.awt.Container.allComponents(): List<java.awt.Component> = buildList {
    for (component in components) {
        add(component)
        if (component is java.awt.Container) addAll(component.allComponents())
    }
}

interface HttpServiceParams {
    val targetHostname: String
    val targetPort: Int
    val usesHttps: Boolean
}

@Serializable
data class SendHttp1Request(
    val content: String,
    override val targetHostname: String,
    override val targetPort: Int,
    override val usesHttps: Boolean
) : HttpServiceParams

@Serializable
data class SendHttp2Request(
    val pseudoHeaders: Map<String, String>,
    val headers: Map<String, String>,
    val requestBody: String,
    override val targetHostname: String,
    override val targetPort: Int,
    override val usesHttps: Boolean
) : HttpServiceParams

@Serializable
data class CreateRepeaterTab(
    val tabName: String?,
    val content: String,
    override val targetHostname: String,
    override val targetPort: Int,
    override val usesHttps: Boolean
) : HttpServiceParams

@Serializable
data class CreateRepeaterTabHttp2(
    val tabName: String?,
    val pseudoHeaders: Map<String, String>,
    val headers: Map<String, String>,
    val requestBody: String,
    override val targetHostname: String,
    override val targetPort: Int,
    override val usesHttps: Boolean
) : HttpServiceParams

@Serializable
data class SendToIntruder(
    val tabName: String?,
    val content: String,
    override val targetHostname: String,
    override val targetPort: Int,
    override val usesHttps: Boolean
) : HttpServiceParams

@Serializable
data class UrlEncode(val content: String)

@Serializable
data class UrlDecode(val content: String)

@Serializable
data class Base64Encode(val content: String)

@Serializable
data class Base64Decode(val content: String)

@Serializable
data class GenerateRandomString(val length: Int, val characterSet: String)

@Serializable
data class SetProjectOptions(val json: String)

@Serializable
data class SetUserOptions(val json: String)

@Serializable
data class SetTaskExecutionEngineState(val running: Boolean)

@Serializable
data class SetProxyInterceptState(val intercepting: Boolean)

@Serializable
data class SetActiveEditorContents(val text: String)

@Serializable
data class GetScannerIssues(val count: Int, val offset: Int)

@Serializable
data class GetProxyHttpHistory(val count: Int, val offset: Int)

@Serializable
data class GetProxyHttpHistoryRegex(val regex: String, val count: Int, val offset: Int)

@Serializable
data class GetOrganizerItems(val count: Int, val offset: Int)

@Serializable
data class GetOrganizerItemsRegex(val regex: String, val count: Int, val offset: Int)

@Serializable
data class GetProxyWebsocketHistory(val count: Int, val offset: Int)

@Serializable
data class GetProxyWebsocketHistoryRegex(val regex: String, val count: Int, val offset: Int)

@Serializable
data class GenerateCollaboratorPayload(
    val customData: String? = null
)

@Serializable
data class GetCollaboratorInteractions(
    val payloadId: String? = null
)

fun HttpServiceParams.toMontoyaService(): HttpService = HttpService.httpService(targetHostname, targetPort, usesHttps)

fun String.toLowerSnakeCase(): String {
    return this
        .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
        .replace(Regex("([A-Z])([A-Z][a-z])"), "$1_$2")
        .replace(Regex("[\\s-]+"), "_")
        .lowercase()
}
