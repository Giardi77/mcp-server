package net.portswigger.mcp.registry

import burp.api.montoya.logging.Logging
import burp.api.montoya.persistence.PersistedObject
import io.mockk.every
import io.mockk.mockk
import io.modelcontextprotocol.kotlin.sdk.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.TextContent
import io.modelcontextprotocol.kotlin.sdk.Tool
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.HistoryStatus
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToolRegistryStorageTest {
    private val logging = mockk<Logging>().apply {
        every { logToError(any<String>()) } returns Unit
        every { logToError(any<String>(), any<Throwable>()) } returns Unit
        every { logToOutput(any<String>()) } returns Unit
    }

    @Test
    fun `disabled tools are hidden denied and excluded from analytics`() = runBlocking {
        val history = ProjectHistoryStore()
        val analytics = ProjectAnalyticsStore()
        val registry = registry(history, analytics)
        registry.registerCoreTool("alpha", "Output: {ok:boolean}", Tool.Input(), emptySchema()) {
            ToolExecutionResult.success(buildJsonObject { put("ok", true) })
        }

        assertTrue(registry.listAdvertisedTools().any { it.name == "alpha" })
        registry.setToolEnabled("core.alpha", false)
        assertFalse(registry.listAdvertisedTools().any { it.name == "alpha" })

        val result = registry.handleCall(CallToolRequest("alpha", JsonObject(emptyMap()), JsonObject(emptyMap())))
        val data = Json.parseToJsonElement((result.content.first() as TextContent).text!!).jsonObject
        assertFalse(result.isError ?: false)
        assertEquals("tool_disabled", data["code"]?.jsonPrimitive?.contentOrNull)
        assertEquals(1, history.rowCount())
        assertEquals(0, analytics.summary().totalCalls)
    }

    @Test
    fun `provider approval token collision rejection and unavailable calls are tracked`() = runBlocking {
        val history = ProjectHistoryStore()
        val analytics = ProjectAnalyticsStore()
        val registry = registry(history, analytics)
        registry.registerCoreTool("alpha", "Output: {ok:boolean}", Tool.Input(), emptySchema()) {
            ToolExecutionResult.success(buildJsonObject { put("ok", true) })
        }
        val connection = FakeProviderConnection("com.example.provider")
        val pending = registry.registerProvider(
            providerId = "com.example.provider",
            displayName = "Example",
            version = "1.0.0",
            token = null,
            tools = listOf(
                ProviderToolRegistration("alpha", "collides", emptySchema()),
                ProviderToolRegistration("example_beta", "works", emptySchema())
            ),
            connection = connection
        )
        assertEquals("pending", pending.status)

        val token = registry.approveProvider("com.example.provider")
        assertNotNull(token)
        val provider = registry.providerSummaries().single { it.providerId == "com.example.provider" }
        assertTrue(provider.tools.single { it.name == "alpha" }.rejectionReason!!.contains("collides"))
        assertTrue(registry.listAdvertisedTools().any { it.name == "example_beta" })

        registry.providerDisconnected("com.example.provider", connection)
        val result = registry.handleCall(CallToolRequest("example_beta", JsonObject(emptyMap()), JsonObject(emptyMap())))
        val data = Json.parseToJsonElement((result.content.first() as TextContent).text!!).jsonObject
        assertTrue(result.isError == true)
        assertEquals("provider_unavailable", data["code"]?.jsonPrimitive?.contentOrNull)
        assertEquals(1, analytics.summary().technicalFailures)
        assertEquals(1, history.rowCount())

        registry.revokeProvider("com.example.provider")
        assertEquals(ProviderRuntimeState.REVOKED, registry.providerSummaries().single { it.providerId == "com.example.provider" }.state)
    }

    @Test
    fun `history chunks flush preserves next row id and analytics`() {
        val history = ProjectHistoryStore()
        val analytics = ProjectAnalyticsStore()
        analytics.recordExecution("core.alpha", "alpha", "core", "Core", technicalFailure = false)

        history.append("core.alpha", "alpha", "core", "Core", HistoryStatus.success, 1, JsonObject(emptyMap()), buildJsonObject { put("ok", true) })
        val first = history.readEvent(1)
        assertNotNull(first)

        history.flush()
        assertEquals(0, history.rowCount())
        assertNull(history.readEvent(1))
        assertEquals(1, analytics.summary().totalCalls)

        history.append("core.alpha", "alpha", "core", "Core", HistoryStatus.success, 1, JsonObject(emptyMap()), buildJsonObject { put("ok", true) })
        assertNotNull(history.readEvent(2))
    }

    private fun registry(history: ProjectHistoryStore, analytics: ProjectAnalyticsStore): ToolRegistry = ToolRegistry(
        globalStateStore = GlobalToolStateStore(),
        historyStore = history,
        analyticsStore = analytics,
        config = config(),
        logging = logging
    )

    private fun config(): McpConfig {
        val storage = mockk<PersistedObject>().apply {
            every { getBoolean(any()) } returns null
            every { getString(any()) } returns ""
            every { getInteger(any()) } returns null
            every { getInteger("port") } returns 9876
            every { getInteger("maxPageSize") } returns 20
            every { getInteger("providerToolTimeoutSeconds") } returns 60
            every { setBoolean(any(), any()) } returns Unit
            every { setString(any(), any()) } returns Unit
            every { setInteger(any(), any()) } returns Unit
        }
        return McpConfig(storage, logging)
    }

    private fun emptySchema(): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(emptyMap()))
    }

    private class FakeProviderConnection(override val providerId: String) : ProviderConnection {
        override suspend fun sendApproval(providerId: String, token: String) = Unit
        override suspend fun callTool(toolName: String, arguments: JsonObject, timeoutMs: Long): ToolExecutionResult =
            ToolExecutionResult.success(buildJsonObject { put("provider", true) })
        override suspend fun close() = Unit
    }
}
