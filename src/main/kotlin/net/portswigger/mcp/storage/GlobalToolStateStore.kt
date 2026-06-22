package net.portswigger.mcp.storage

import burp.api.montoya.persistence.Preferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private const val GLOBAL_STATE_KEY = "mcp.global.state.v1"

private val stateJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
data class GlobalState(
    val schemaVersion: Int = 1,
    val coreTools: Map<String, StoredToolState> = emptyMap(),
    val providers: Map<String, StoredProviderState> = emptyMap(),
    val ui: StoredUiState = StoredUiState()
)

@Serializable
data class StoredToolState(
    val toolId: String,
    val name: String,
    val description: String = "",
    val enabled: Boolean = true,
    val rejectedReason: String? = null,
    val inputSchema: JsonObject? = null,
    val lastSeenStatus: String = "live"
)

@Serializable
data class StoredProviderState(
    val providerId: String,
    val displayName: String,
    val version: String,
    val status: StoredProviderStatus = StoredProviderStatus.PENDING,
    val token: String? = null,
    val tools: Map<String, StoredToolState> = emptyMap()
)

@Serializable
enum class StoredProviderStatus {
    PENDING,
    APPROVED,
    REVOKED
}

@Serializable
data class StoredUiState(
    val historyColumns: Map<String, Boolean> = mapOf(
        "timestamp" to true,
        "tool" to true,
        "provider" to true,
        "status" to true,
        "duration" to true,
        "inputSize" to true,
        "outputSize" to true
    )
)

class GlobalToolStateStore(private val preferences: Preferences? = null) {
    private val lock = Any()
    private var memoryState: GlobalState = GlobalState()

    fun getState(): GlobalState = synchronized(lock) { readState() }

    fun rememberCoreTool(toolId: String, name: String, description: String) = update { state ->
        val existing = state.coreTools[toolId]
        state.copy(
            coreTools = state.coreTools + (toolId to StoredToolState(
                toolId = toolId,
                name = name,
                description = description,
                enabled = existing?.enabled ?: true,
                lastSeenStatus = "live"
            ))
        )
    }

    fun isToolEnabled(toolId: String): Boolean = synchronized(lock) {
        val state = readState()
        state.coreTools[toolId]?.enabled
            ?: state.providers.values.firstNotNullOfOrNull { it.tools[toolId]?.enabled }
            ?: true
    }

    fun setToolEnabled(toolId: String, enabled: Boolean) = update { state ->
        when {
            state.coreTools.containsKey(toolId) -> state.copy(
                coreTools = state.coreTools + (toolId to state.coreTools.getValue(toolId).copy(enabled = enabled))
            )

            else -> state.copy(
                providers = state.providers.mapValues { (_, provider) ->
                    if (provider.tools.containsKey(toolId)) {
                        provider.copy(tools = provider.tools + (toolId to provider.tools.getValue(toolId).copy(enabled = enabled)))
                    } else {
                        provider
                    }
                }
            )
        }
    }

    fun upsertPendingProvider(providerId: String, displayName: String, version: String, tools: List<StoredToolState>) = update { state ->
        val existing = state.providers[providerId]
        val storedTools = mergeProviderTools(existing, tools)
        state.copy(
            providers = state.providers + (providerId to StoredProviderState(
                providerId = providerId,
                displayName = displayName,
                version = version,
                status = if (existing?.status == StoredProviderStatus.APPROVED) StoredProviderStatus.APPROVED else StoredProviderStatus.PENDING,
                token = existing?.token,
                tools = storedTools
            ))
        )
    }

    fun approveProvider(providerId: String, token: String) = update { state ->
        val existing = state.providers[providerId] ?: return@update state
        state.copy(
            providers = state.providers + (providerId to existing.copy(status = StoredProviderStatus.APPROVED, token = token))
        )
    }

    fun revokeProvider(providerId: String) = update { state ->
        val existing = state.providers[providerId] ?: return@update state
        state.copy(
            providers = state.providers + (providerId to existing.copy(status = StoredProviderStatus.REVOKED, token = null))
        )
    }

    fun removeProvider(providerId: String) = update { state ->
        state.copy(providers = state.providers - providerId)
    }

    fun rememberProviderTools(providerId: String, displayName: String, version: String, status: StoredProviderStatus, token: String?, tools: List<StoredToolState>) = update { state ->
        val existing = state.providers[providerId]
        state.copy(
            providers = state.providers + (providerId to StoredProviderState(
                providerId = providerId,
                displayName = displayName,
                version = version,
                status = status,
                token = token ?: existing?.token,
                tools = mergeProviderTools(existing, tools)
            ))
        )
    }

    fun setHistoryColumnVisible(column: String, visible: Boolean) = update { state ->
        state.copy(ui = state.ui.copy(historyColumns = state.ui.historyColumns + (column to visible)))
    }

    private fun mergeProviderTools(existing: StoredProviderState?, incoming: List<StoredToolState>): Map<String, StoredToolState> {
        val merged = existing?.tools?.toMutableMap() ?: mutableMapOf()
        incoming.forEach { tool ->
            val old = merged[tool.toolId]
            merged[tool.toolId] = tool.copy(enabled = old?.enabled ?: tool.enabled)
        }
        return merged
    }

    private fun update(block: (GlobalState) -> GlobalState) = synchronized(lock) {
        val next = block(readState())
        writeState(next)
    }

    private fun readState(): GlobalState {
        val raw = preferences?.getString(GLOBAL_STATE_KEY)
        if (raw.isNullOrBlank()) return memoryState
        return runCatching { stateJson.decodeFromString<GlobalState>(raw) }.getOrDefault(GlobalState())
    }

    private fun writeState(state: GlobalState) {
        memoryState = state
        preferences?.setString(GLOBAL_STATE_KEY, stateJson.encodeToString(state))
    }
}
