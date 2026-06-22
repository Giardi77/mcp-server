package net.portswigger.mcp.registry

import burp.api.montoya.logging.Logging
import io.modelcontextprotocol.kotlin.sdk.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.ListToolsRequest
import io.modelcontextprotocol.kotlin.sdk.ListToolsResult
import io.modelcontextprotocol.kotlin.sdk.Method
import io.modelcontextprotocol.kotlin.sdk.Tool
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.portswigger.mcp.config.ListenerHandle
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.HistoryStatus
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import net.portswigger.mcp.storage.StoredProviderStatus
import net.portswigger.mcp.storage.StoredToolState
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.system.measureTimeMillis

interface ProviderConnection {
    val providerId: String
    suspend fun sendApproval(providerId: String, token: String)
    suspend fun callTool(toolName: String, arguments: JsonObject, timeoutMs: Long): ToolExecutionResult
    suspend fun close()
}

data class ProviderToolRegistration(
    val name: String,
    val description: String,
    val inputSchema: JsonObject
)

data class ProviderRegistrationResult(
    val status: String,
    val message: String,
    val token: String? = null,
    val tools: List<ProviderToolValidationResult> = emptyList()
)

data class ProviderToolValidationResult(
    val toolId: String,
    val name: String,
    val accepted: Boolean,
    val reason: String? = null
)

private data class CoreToolRegistration(
    val descriptor: ToolDescriptor,
    val handler: suspend (JsonObject) -> ToolExecutionResult
)

private data class ProviderEntry(
    val providerId: String,
    var displayName: String,
    var version: String,
    var state: ProviderRuntimeState,
    var token: String? = null,
    var connection: ProviderConnection? = null,
    val tools: MutableMap<String, ProviderToolState> = linkedMapOf()
)

private data class ProviderToolState(
    val toolId: String,
    val name: String,
    val description: String,
    val inputSchemaJson: JsonObject,
    var enabled: Boolean = true,
    var rejectionReason: String? = null,
    var unavailable: Boolean = false
)

class ToolRegistry(
    private val globalStateStore: GlobalToolStateStore,
    private val historyStore: ProjectHistoryStore,
    private val analyticsStore: ProjectAnalyticsStore,
    private val config: McpConfig,
    private val logging: Logging,
    private val storageWarningSink: (Long) -> Unit = {}
) {
    private val lock = Any()
    private val coreTools = linkedMapOf<String, CoreToolRegistration>()
    private val providers = linkedMapOf<String, ProviderEntry>()
    private val sessions = CopyOnWriteArraySet<ServerSession>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    @Volatile var bridgeError: String? = null
        private set

    init {
        loadStoredProviders()
    }

    fun addChangeListener(listener: () -> Unit): ListenerHandle {
        listeners.add(listener)
        return ListenerHandle { listeners.remove(listener) }
    }

    fun registerCoreTool(
        name: String,
        description: String,
        inputSchema: Tool.Input,
        inputSchemaJson: JsonObject,
        handler: suspend (JsonObject) -> ToolExecutionResult
    ) {
        val toolId = coreToolId(name)
        synchronized(lock) {
            globalStateStore.rememberCoreTool(toolId, name, description)
            val enabled = globalStateStore.isToolEnabled(toolId)
            coreTools[toolId] = CoreToolRegistration(
                ToolDescriptor(
                    toolId = toolId,
                    providerId = CORE_PROVIDER_ID,
                    providerDisplayName = CORE_PROVIDER_NAME,
                    name = name,
                    description = description,
                    inputSchema = inputSchema,
                    inputSchemaJson = inputSchemaJson,
                    source = ToolSource.CORE,
                    enabled = enabled
                ),
                handler
            )
        }
        notifyCatalogChanged()
    }

    fun bindSession(session: ServerSession) {
        sessions.add(session)
        session.onClose { sessions.remove(session) }
        session.setRequestHandler<ListToolsRequest>(Method.Defined.ToolsList) { _, _ ->
            ListToolsResult(tools = listAdvertisedTools().map { it.toMcpTool() }, nextCursor = null)
        }
        session.setRequestHandler<CallToolRequest>(Method.Defined.ToolsCall) { request, _ ->
            handleCall(request)
        }
    }

    fun listAdvertisedTools(): List<ToolDescriptor> = synchronized(lock) {
        allDescriptorsLocked().filter { it.advertised() }
    }

    fun listAllTools(): List<ToolDescriptor> = synchronized(lock) { allDescriptorsLocked() }

    fun providerSummaries(): List<ProviderSummary> = synchronized(lock) {
        providers.values.map { entry ->
            ProviderSummary(
                providerId = entry.providerId,
                displayName = entry.displayName,
                version = entry.version,
                state = entry.state,
                tools = descriptorsForProvider(entry)
            )
        }
    }

    fun setToolEnabled(toolId: String, enabled: Boolean) {
        synchronized(lock) {
            globalStateStore.setToolEnabled(toolId, enabled)
            coreTools[toolId]?.let { coreTools[toolId] = it.copy(descriptor = it.descriptor.copy(enabled = enabled)) }
            providers.values.forEach { provider -> provider.tools[toolId]?.enabled = enabled }
        }
        notifyCatalogChanged()
    }

    fun setBridgeUnavailable(error: Throwable?) {
        bridgeError = error?.message ?: error?.javaClass?.simpleName
        notifyUiChanged()
    }

    suspend fun registerProvider(
        providerId: String,
        displayName: String,
        version: String,
        token: String?,
        tools: List<ProviderToolRegistration>,
        connection: ProviderConnection
    ): ProviderRegistrationResult {
        if (!isValidProviderId(providerId)) {
            logging.logToError("Rejected provider with invalid ID: $providerId")
            return ProviderRegistrationResult("rejected", "Invalid provider ID")
        }
        synchronized(lock) {
            val duplicateLive = providers[providerId]?.connection
            if (duplicateLive != null && duplicateLive !== connection) {
                logging.logToError("Rejected duplicate provider connection: $providerId")
                return ProviderRegistrationResult("rejected", "Provider ID already connected")
            }
        }

        val existing = synchronized(lock) { providers[providerId] }
        return when {
            existing?.state == ProviderRuntimeState.REVOKED -> {
                logging.logToError("Rejected revoked provider reconnect: $providerId")
                ProviderRegistrationResult("rejected", "Provider token was revoked")
            }

            existing?.state in setOf(ProviderRuntimeState.APPROVED_LIVE, ProviderRuntimeState.APPROVED_UNAVAILABLE) -> {
                if (token != null && token == existing?.token) {
                    val results = acceptApprovedProvider(providerId, displayName, version, token, tools, connection)
                    ProviderRegistrationResult("approved", "Provider approved", token, results)
                } else {
                    logging.logToError("Rejected provider with invalid token: $providerId")
                    ProviderRegistrationResult("rejected", "Invalid provider token")
                }
            }

            else -> {
                val results = rememberPendingProvider(providerId, displayName, version, tools, connection)
                ProviderRegistrationResult("pending", "Awaiting user approval", tools = results)
            }
        }
    }

    fun registerProviderTool(providerId: String, tool: ProviderToolRegistration): ProviderToolValidationResult {
        val result = synchronized(lock) {
            val provider = providers[providerId] ?: return@synchronized ProviderToolValidationResult(providerToolId(providerId, tool.name), tool.name, false, "Unknown provider")
            validateAndStoreProviderTool(provider, tool, provider.state != ProviderRuntimeState.PENDING)
        }
        notifyCatalogChanged()
        return result
    }

    fun unregisterProviderTool(providerId: String, toolName: String): Boolean {
        val removed = synchronized(lock) {
            val provider = providers[providerId] ?: return@synchronized false
            val toolId = providerToolId(providerId, toolName)
            provider.tools.remove(toolId) != null
        }
        if (removed) {
            persistProvider(providerId)
            notifyCatalogChanged()
        }
        return removed
    }

    fun approveProvider(providerId: String): String? {
        val token = generateBearerToken()
        val connection: ProviderConnection?
        synchronized(lock) {
            val provider = providers[providerId] ?: return null
            provider.state = if (provider.connection != null) ProviderRuntimeState.APPROVED_LIVE else ProviderRuntimeState.APPROVED_UNAVAILABLE
            provider.token = token
            provider.tools.values.forEach { tool ->
                val validation = validateProviderTool(provider, tool.name, tool.inputSchemaJson, tool.toolId)
                tool.rejectionReason = validation
                tool.unavailable = provider.connection == null
            }
            globalStateStore.approveProvider(providerId, token)
            persistProviderLocked(provider)
            connection = provider.connection
        }
        if (connection != null) {
            CoroutineScope(Dispatchers.IO).launch { connection.sendApproval(providerId, token) }
        }
        notifyCatalogChanged()
        return token
    }

    fun revokeProvider(providerId: String) {
        val connection = synchronized(lock) {
            val provider = providers[providerId] ?: return
            provider.state = ProviderRuntimeState.REVOKED
            provider.token = null
            provider.connection.also { provider.connection = null }
        }
        globalStateStore.revokeProvider(providerId)
        CoroutineScope(Dispatchers.IO).launch { connection?.close() }
        notifyCatalogChanged()
    }

    fun cleanupProvider(providerId: String) {
        val connection = synchronized(lock) { providers.remove(providerId)?.connection }
        globalStateStore.removeProvider(providerId)
        CoroutineScope(Dispatchers.IO).launch { connection?.close() }
        notifyCatalogChanged()
    }

    fun providerDisconnected(providerId: String, connection: ProviderConnection) {
        synchronized(lock) {
            val provider = providers[providerId] ?: return
            if (provider.connection !== connection) return
            provider.connection = null
            if (provider.state == ProviderRuntimeState.APPROVED_LIVE) provider.state = ProviderRuntimeState.APPROVED_UNAVAILABLE
            provider.tools.values.forEach { it.unavailable = true }
            persistProviderLocked(provider)
        }
        notifyCatalogChanged()
    }

    suspend fun handleCall(request: CallToolRequest): io.modelcontextprotocol.kotlin.sdk.CallToolResult {
        val started = System.nanoTime()
        val arguments = request.arguments
        val target = synchronized(lock) { findToolForCallLocked(request.name) }
        val result = when (target) {
            null -> ToolExecutionResult.technicalFailure("Unknown tool", "tool_not_found")
            is CallTarget.Disabled -> ToolExecutionResult.policyDenial("tool_disabled", "Tool disabled by user", countAnalytics = false)
            is CallTarget.ProviderUnavailable -> ToolExecutionResult.technicalFailure(target.message, target.code)
            is CallTarget.Core -> runCatching { target.registration.handler(arguments) }.getOrElse {
                ToolExecutionResult.technicalFailure(it.message ?: it.javaClass.simpleName, "tool_execution_failed")
            }
            is CallTarget.Provider -> callProvider(target, arguments)
        }
        val durationMs = max(0L, (System.nanoTime() - started) / 1_000_000L)
        recordExecution(target?.descriptor, request.name, arguments, result, durationMs)
        return result.toCallToolResult()
    }

    private suspend fun callProvider(target: CallTarget.Provider, arguments: JsonObject): ToolExecutionResult {
        val validationError = validateArguments(target.providerTool.inputSchemaJson, arguments)
        if (validationError != null) return ToolExecutionResult.technicalFailure(validationError, "schema_validation_failed")
        val connection = synchronized(lock) { providers[target.descriptor.providerId]?.connection }
            ?: return ToolExecutionResult.technicalFailure("Provider is unavailable", "provider_unavailable")
        return connection.callTool(target.descriptor.name, arguments, config.providerToolTimeoutSeconds * 1000L)
    }

    private fun recordExecution(
        descriptor: ToolDescriptor?,
        requestedName: String,
        arguments: JsonObject,
        result: ToolExecutionResult,
        durationMs: Long
    ) {
        if (descriptor != null && result.countAnalytics) {
            analyticsStore.recordExecution(
                toolId = descriptor.toolId,
                toolName = descriptor.name,
                providerId = descriptor.providerId,
                providerName = descriptor.providerDisplayName,
                technicalFailure = result.isError
            )
        }
        runCatching {
            val thresholds = historyStore.append(
                toolId = descriptor?.toolId ?: "unknown.$requestedName",
                toolName = descriptor?.name ?: requestedName,
                providerId = descriptor?.providerId ?: "unknown",
                providerName = descriptor?.providerDisplayName ?: "Unknown",
                status = if (result.isError) HistoryStatus.technical_failure else HistoryStatus.success,
                durationMs = durationMs,
                input = arguments,
                output = result.data
            )
            thresholds.forEach(storageWarningSink)
        }.onFailure {
            logging.logToError("Failed to write MCP history: ${it.message}")
        }
    }

    private fun acceptApprovedProvider(
        providerId: String,
        displayName: String,
        version: String,
        token: String,
        tools: List<ProviderToolRegistration>,
        connection: ProviderConnection
    ): List<ProviderToolValidationResult> {
        val results = synchronized(lock) {
            val provider = providers.getOrPut(providerId) {
                ProviderEntry(providerId, displayName, version, ProviderRuntimeState.APPROVED_LIVE, token)
            }
            provider.displayName = displayName
            provider.version = version
            provider.state = ProviderRuntimeState.APPROVED_LIVE
            provider.token = token
            provider.connection = connection
            provider.tools.values.forEach { it.unavailable = true }
            val validationResults = tools.map { validateAndStoreProviderTool(provider, it, reserveNames = true) }
            persistProviderLocked(provider)
            validationResults
        }
        notifyCatalogChanged()
        return results
    }

    private fun rememberPendingProvider(
        providerId: String,
        displayName: String,
        version: String,
        tools: List<ProviderToolRegistration>,
        connection: ProviderConnection
    ): List<ProviderToolValidationResult> {
        val results = synchronized(lock) {
            val provider = providers.getOrPut(providerId) {
                ProviderEntry(providerId, displayName, version, ProviderRuntimeState.PENDING)
            }
            provider.displayName = displayName
            provider.version = version
            provider.state = ProviderRuntimeState.PENDING
            provider.connection = connection
            val validationResults = tools.map { validateAndStoreProviderTool(provider, it, reserveNames = false) }
            globalStateStore.upsertPendingProvider(providerId, displayName, version, provider.tools.values.map { it.toStoredTool() })
            validationResults
        }
        notifyUiChanged()
        return results
    }

    private fun validateAndStoreProviderTool(
        provider: ProviderEntry,
        tool: ProviderToolRegistration,
        reserveNames: Boolean
    ): ProviderToolValidationResult {
        val toolId = providerToolId(provider.providerId, tool.name)
        val reason = if (!isValidToolName(tool.name)) {
            "Invalid tool name"
        } else if (!isValidInputSchema(tool.inputSchema)) {
            "Invalid input schema"
        } else if (reserveNames) {
            validateProviderTool(provider, tool.name, tool.inputSchema, toolId)
        } else null
        val existingEnabled = provider.tools[toolId]?.enabled ?: globalStateStore.isToolEnabled(toolId)
        provider.tools[toolId] = ProviderToolState(
            toolId = toolId,
            name = tool.name,
            description = tool.description,
            inputSchemaJson = tool.inputSchema,
            enabled = existingEnabled,
            rejectionReason = reason,
            unavailable = provider.state != ProviderRuntimeState.APPROVED_LIVE
        )
        persistProviderLocked(provider)
        return ProviderToolValidationResult(toolId, tool.name, reason == null, reason)
    }

    private fun validateProviderTool(provider: ProviderEntry, toolName: String, inputSchema: JsonObject, toolId: String): String? {
        if (!isValidToolName(toolName)) return "Invalid tool name"
        if (!isValidInputSchema(inputSchema)) return "Invalid input schema"
        val colliding = allDescriptorsLocked()
            .filterNot { it.toolId == toolId }
            .firstOrNull { it.name == toolName && it.providerState != ProviderRuntimeState.PENDING }
        return if (colliding != null) "MCP-visible tool name collides with ${colliding.toolId}" else null
    }

    private fun persistProvider(providerId: String) = synchronized(lock) {
        providers[providerId]?.let { persistProviderLocked(it) }
    }

    private fun persistProviderLocked(provider: ProviderEntry) {
        val status = when (provider.state) {
            ProviderRuntimeState.PENDING -> StoredProviderStatus.PENDING
            ProviderRuntimeState.REVOKED -> StoredProviderStatus.REVOKED
            ProviderRuntimeState.APPROVED_LIVE, ProviderRuntimeState.APPROVED_UNAVAILABLE -> StoredProviderStatus.APPROVED
        }
        globalStateStore.rememberProviderTools(
            providerId = provider.providerId,
            displayName = provider.displayName,
            version = provider.version,
            status = status,
            token = provider.token,
            tools = provider.tools.values.map { it.toStoredTool() }
        )
    }

    private fun ProviderToolState.toStoredTool(): StoredToolState = StoredToolState(
        toolId = toolId,
        name = name,
        description = description,
        enabled = enabled,
        rejectedReason = rejectionReason,
        inputSchema = inputSchemaJson,
        lastSeenStatus = when {
            rejectionReason != null -> "rejected"
            unavailable -> "unavailable"
            else -> "live"
        }
    )

    private fun loadStoredProviders() {
        val state = globalStateStore.getState()
        state.providers.values.forEach { stored ->
            val runtime = when (stored.status) {
                StoredProviderStatus.PENDING -> ProviderRuntimeState.PENDING
                StoredProviderStatus.REVOKED -> ProviderRuntimeState.REVOKED
                StoredProviderStatus.APPROVED -> ProviderRuntimeState.APPROVED_UNAVAILABLE
            }
            providers[stored.providerId] = ProviderEntry(
                providerId = stored.providerId,
                displayName = stored.displayName,
                version = stored.version,
                state = runtime,
                token = stored.token,
                connection = null,
                tools = stored.tools.values.associate { tool ->
                    tool.toolId to ProviderToolState(
                        toolId = tool.toolId,
                        name = tool.name,
                        description = tool.description,
                        inputSchemaJson = tool.inputSchema ?: JsonObject(emptyMap()),
                        enabled = tool.enabled,
                        rejectionReason = tool.rejectedReason,
                        unavailable = true
                    )
                }.toMutableMap()
            )
        }
    }

    private fun descriptorsForProvider(provider: ProviderEntry): List<ToolDescriptor> = provider.tools.values.map { tool ->
        ToolDescriptor(
            toolId = tool.toolId,
            providerId = provider.providerId,
            providerDisplayName = provider.displayName,
            name = tool.name,
            description = tool.description,
            inputSchema = toolInputFromSchema(tool.inputSchemaJson),
            inputSchemaJson = tool.inputSchemaJson,
            source = ToolSource.PROVIDER,
            providerState = provider.state,
            toolState = when {
                tool.rejectionReason != null -> ToolRuntimeState.REJECTED
                provider.state == ProviderRuntimeState.APPROVED_LIVE && !tool.unavailable -> ToolRuntimeState.LIVE
                else -> ToolRuntimeState.UNAVAILABLE
            },
            enabled = tool.enabled,
            rejectionReason = tool.rejectionReason
        )
    }

    private fun allDescriptorsLocked(): List<ToolDescriptor> = buildList {
        addAll(coreTools.values.map { it.descriptor.copy(enabled = globalStateStore.isToolEnabled(it.descriptor.toolId)) })
        providers.values.forEach { addAll(descriptorsForProvider(it)) }
    }

    private fun findToolForCallLocked(name: String): CallTarget? {
        val descriptors = allDescriptorsLocked().filter { it.name == name }
        val advertised = descriptors.firstOrNull { it.advertised() }
        if (advertised != null) {
            return if (advertised.source == ToolSource.CORE) {
                CallTarget.Core(advertised, coreTools.getValue(advertised.toolId))
            } else {
                val provider = providers.getValue(advertised.providerId)
                CallTarget.Provider(advertised, provider.tools.getValue(advertised.toolId))
            }
        }
        val known = descriptors.firstOrNull() ?: return null
        if (!known.enabled) return CallTarget.Disabled(known)
        if (known.source == ToolSource.PROVIDER) {
            return when (known.providerState) {
                ProviderRuntimeState.PENDING -> CallTarget.ProviderUnavailable(known, "Provider is not approved", "provider_unapproved")
                ProviderRuntimeState.REVOKED -> CallTarget.ProviderUnavailable(known, "Provider is not approved", "provider_unapproved")
                ProviderRuntimeState.APPROVED_UNAVAILABLE -> CallTarget.ProviderUnavailable(known, "Provider is unavailable", "provider_unavailable")
                ProviderRuntimeState.APPROVED_LIVE -> CallTarget.ProviderUnavailable(known, known.rejectionReason ?: "Provider tool is unavailable", if (known.rejectionReason != null) "tool_rejected" else "provider_unavailable")
            }
        }
        return null
    }

    private fun notifyCatalogChanged() {
        notifyUiChanged()
        CoroutineScope(Dispatchers.IO).launch {
            sessions.forEach { session ->
                runCatching { session.sendToolListChanged() }
                    .onFailure { logging.logToError("Failed to send tools/list_changed: ${it.message}") }
            }
        }
    }

    private fun notifyUiChanged() {
        listeners.forEach { listener -> runCatching { listener() } }
    }

    private fun generateBearerToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

private sealed class CallTarget(open val descriptor: ToolDescriptor) {
    data class Core(override val descriptor: ToolDescriptor, val registration: CoreToolRegistration) : CallTarget(descriptor)
    data class Provider(override val descriptor: ToolDescriptor, val providerTool: ProviderToolState) : CallTarget(descriptor)
    data class Disabled(override val descriptor: ToolDescriptor) : CallTarget(descriptor)
    data class ProviderUnavailable(override val descriptor: ToolDescriptor, val message: String, val code: String) : CallTarget(descriptor)
}

private fun isValidToolName(name: String): Boolean = name.length in 1..64 && name.matches(Regex("^[A-Za-z0-9_-]+$"))

private fun isValidProviderId(providerId: String): Boolean =
    providerId.length in 1..128 && providerId.matches(Regex("^[a-z0-9]+(\\.[a-z0-9][a-z0-9-]*)+$"))

private fun isValidInputSchema(schema: JsonObject): Boolean =
    schema["type"]?.jsonPrimitive?.contentOrNull == null || schema["type"]?.jsonPrimitive?.contentOrNull == "object"

private fun toolInputFromSchema(schema: JsonObject): Tool.Input {
    val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
    val required = (schema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
    return Tool.Input(properties = properties, required = required)
}

private fun validateArguments(schema: JsonObject, arguments: JsonObject): String? {
    val required = (schema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
    required.firstOrNull { it !in arguments }?.let { return "Missing required argument: $it" }
    val properties = schema["properties"] as? JsonObject ?: return null
    for ((name, propertySchema) in properties) {
        val value = arguments[name] ?: continue
        val expectedType = (propertySchema as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull ?: continue
        val ok = when (expectedType) {
            "string" -> value is JsonPrimitive && value.isString
            "integer", "number" -> value is JsonPrimitive && value.jsonPrimitive.contentOrNull?.toDoubleOrNull() != null
            "boolean" -> value is JsonPrimitive && value.booleanOrNull != null
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            else -> true
        }
        if (!ok) return "Invalid argument type for $name"
    }
    return null
}

