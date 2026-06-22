package net.portswigger.mcp.bridge

import burp.api.montoya.logging.Logging
import burp.api.montoya.persistence.PersistedObject
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ProviderBridgeServerTest {
    private val logging = mockk<Logging>().apply {
        every { logToError(any<String>()) } returns Unit
        every { logToError(any<String>(), any<Throwable>()) } returns Unit
        every { logToOutput(any<String>()) } returns Unit
    }

    @Test
    fun `provider register stays pending and approval sends token notification`() {
        runBlocking {
            val mcpPort = findAvailablePortPair()
            val registry = ToolRegistry(GlobalToolStateStore(), ProjectHistoryStore(), ProjectAnalyticsStore(), config(mcpPort), logging)
            val bridge = ProviderBridgeServer(registry, logging)
            val listener = QueueingWebSocketListener()
            try {
                bridge.start("127.0.0.1", mcpPort)
                val socket = HttpClient.newHttpClient().newWebSocketBuilder()
                    .buildAsync(URI.create("ws://127.0.0.1:${mcpPort + PROVIDER_BRIDGE_PORT_OFFSET}$PROVIDER_BRIDGE_PATH"), listener)
                    .get(3, TimeUnit.SECONDS)

                socket.sendText(providerRegisterJson(), true).join()
                val pending = Json.parseToJsonElement(listener.messages.poll(3, TimeUnit.SECONDS)).jsonObject
                assertEquals("pending", pending["result"]!!.jsonObject["status"]!!.jsonPrimitive.contentOrNull)

                registry.approveProvider("com.example.bridge")
                val approved = Json.parseToJsonElement(listener.messages.poll(3, TimeUnit.SECONDS)).jsonObject
                assertEquals("provider/approved", approved["method"]!!.jsonPrimitive.contentOrNull)
                assertNotNull(approved["params"]!!.jsonObject["token"]!!.jsonPrimitive.contentOrNull)
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").join()
            } finally {
                bridge.stop()
            }
        }
    }

    private fun providerRegisterJson(): String = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", "1")
        put("method", "provider/register")
        put("params", buildJsonObject {
            put("protocolVersion", 1)
            put("provider", buildJsonObject {
                put("id", "com.example.bridge")
                put("displayName", "Bridge")
                put("version", "1.0.0")
            })
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("name", "bridge_tool")
                    put("description", "Bridge tool")
                    put("inputSchema", buildJsonObject {
                        put("type", "object")
                        put("properties", JsonObject(emptyMap()))
                    })
                })
            })
        })
    }.toString()

    private fun config(port: Int): McpConfig {
        val storage = mockk<PersistedObject>().apply {
            every { getBoolean(any()) } returns null
            every { getString(any()) } returns ""
            every { getInteger(any()) } returns null
            every { getInteger("port") } returns port
            every { getInteger("maxPageSize") } returns 20
            every { getInteger("providerToolTimeoutSeconds") } returns 60
            every { setBoolean(any(), any()) } returns Unit
            every { setString(any(), any()) } returns Unit
            every { setInteger(any(), any()) } returns Unit
        }
        return McpConfig(storage, logging)
    }

    private fun findAvailablePortPair(): Int {
        for (candidate in 20_000..60_000) {
            if (isFree(candidate) && isFree(candidate + PROVIDER_BRIDGE_PORT_OFFSET)) return candidate
        }
        error("No available adjacent port pair")
    }

    private fun isFree(port: Int): Boolean = runCatching { ServerSocket(port).use { } }.isSuccess

    private class QueueingWebSocketListener : WebSocket.Listener {
        val messages = LinkedBlockingQueue<String>()
        private val partial = StringBuilder()

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*> {
            partial.append(data)
            if (last) {
                messages.add(partial.toString())
                partial.setLength(0)
            }
            webSocket.request(1)
            return CompletableFuture.completedFuture(null)
        }
    }
}
