package net.portswigger.mcp.storage

import burp.api.montoya.persistence.PersistedObject
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val ANALYTICS_KEY = "mcp.analytics.v1"

private val analyticsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
data class AnalyticsState(
    val schemaVersion: Int = 1,
    val totalCalls: Long = 0,
    val technicalFailures: Long = 0,
    val perTool: Map<String, ToolAnalytics> = emptyMap()
)

@Serializable
data class ToolAnalytics(
    val toolId: String,
    val toolName: String,
    val providerId: String,
    val providerName: String,
    val calls: Long = 0,
    val technicalFailures: Long = 0
)

data class AnalyticsSummary(
    val totalCalls: Long,
    val technicalFailures: Long,
    val topTools: List<ToolAnalytics>,
    val perTool: Map<String, ToolAnalytics>
)

class ProjectAnalyticsStore(private val storage: PersistedObject? = null) {
    private val lock = Any()
    private var memoryState = AnalyticsState()

    fun recordExecution(
        toolId: String,
        toolName: String,
        providerId: String,
        providerName: String,
        technicalFailure: Boolean
    ) = synchronized(lock) {
        val state = readState()
        val existing = state.perTool[toolId] ?: ToolAnalytics(
            toolId = toolId,
            toolName = toolName,
            providerId = providerId,
            providerName = providerName
        )
        val updatedTool = existing.copy(
            toolName = toolName,
            providerId = providerId,
            providerName = providerName,
            calls = existing.calls + 1,
            technicalFailures = existing.technicalFailures + if (technicalFailure) 1 else 0
        )
        writeState(
            state.copy(
                totalCalls = state.totalCalls + 1,
                technicalFailures = state.technicalFailures + if (technicalFailure) 1 else 0,
                perTool = state.perTool + (toolId to updatedTool)
            )
        )
    }

    fun summary(): AnalyticsSummary = synchronized(lock) {
        val state = readState()
        AnalyticsSummary(
            totalCalls = state.totalCalls,
            technicalFailures = state.technicalFailures,
            topTools = state.perTool.values.sortedByDescending { it.calls }.take(3),
            perTool = state.perTool
        )
    }

    private fun readState(): AnalyticsState {
        val raw = storage?.getString(ANALYTICS_KEY)
        if (raw.isNullOrBlank()) return memoryState
        return runCatching { analyticsJson.decodeFromString<AnalyticsState>(raw) }.getOrDefault(AnalyticsState())
    }

    private fun writeState(state: AnalyticsState) {
        memoryState = state
        storage?.setString(ANALYTICS_KEY, analyticsJson.encodeToString(state))
    }
}
