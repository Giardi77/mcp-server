package net.portswigger.mcp.bridge

import burp.api.montoya.logging.Logging
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.portswigger.mcp.registry.ProviderConnection
import net.portswigger.mcp.registry.ProviderToolRegistration
import net.portswigger.mcp.registry.ToolExecutionResult
import net.portswigger.mcp.registry.ToolRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

const val PROVIDER_BRIDGE_PORT_OFFSET = 1
const val PROVIDER_BRIDGE_PATH = "/provider"
private const val PROVIDER_PROTOCOL_VERSION = 1

private val rpcJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

class ProviderBridgeServer(
    private val registry: ToolRegistry,
    private val logging: Logging
) {
    private var server: EmbeddedServer<*, *>? = null

    fun start(host: String, mcpPort: Int) {
        stop()
        val bridgePort = mcpPort + PROVIDER_BRIDGE_PORT_OFFSET
        server = embeddedServer(Netty, port = bridgePort, host = host) {
            install(WebSockets)
            routing {
                webSocket(PROVIDER_BRIDGE_PATH) {
                    KtorProviderConnection(this, registry, logging).run()
                }
                webSocket("/") {
                    KtorProviderConnection(this, registry, logging).run()
                }
            }
        }.apply { start(wait = false) }
        registry.setBridgeUnavailable(null)
        logging.logToOutput("Started MCP provider bridge on $host:$bridgePort")
    }

    fun stop() {
        server?.stop(1000, 5000, TimeUnit.MILLISECONDS)
        server = null
    }
}

private class KtorProviderConnection(
    private val session: DefaultWebSocketServerSession,
    private val registry: ToolRegistry,
    private val logging: Logging
) : ProviderConnection {
    override var providerId: String = ""
        private set

    private val requestIds = AtomicLong(1)
    private val pendingResponses = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val callMutex = Mutex()

    suspend fun run() {
        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                handleMessage(frame.readText())
            }
        } catch (_: ClosedReceiveChannelException) {
            // Normal close.
        } catch (e: Exception) {
            logging.logToError("Provider bridge connection failed: ${e.message}")
        } finally {
            if (providerId.isNotBlank()) registry.providerDisconnected(providerId, this)
        }
    }

    override suspend fun sendApproval(providerId: String, token: String) {
        sendNotification("provider/approved", buildJsonObject {
            put("providerId", providerId)
            put("token", token)
        })
    }

    override suspend fun callTool(toolName: String, arguments: JsonObject, timeoutMs: Long): ToolExecutionResult = callMutex.withLock {
        val id = requestIds.getAndIncrement().toString()
        val deferred = CompletableDeferred<JsonObject>()
        pendingResponses[id] = deferred
        val request = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", "tool/call")
            put("params", buildJsonObject {
                put("callId", id)
                put("toolName", toolName)
                put("arguments", arguments)
            })
        }
        return@withLock try {
            send(request)
            val response = withTimeout(timeoutMs) { deferred.await() }
            val error = response["error"] as? JsonObject
            if (error != null) {
                val message = error["message"]?.jsonPrimitive?.contentOrNull ?: "Provider tool failed"
                val code = error["code"]?.jsonPrimitive?.contentOrNull ?: "provider_error"
                ToolExecutionResult.technicalFailure(message, code)
            } else {
                val data = response["result"]?.jsonObject?.get("data") as? JsonObject
                if (data == null) {
                    ToolExecutionResult.technicalFailure("Provider returned non-object data", "provider_invalid_result")
                } else {
                    ToolExecutionResult.success(data)
                }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            ToolExecutionResult.technicalFailure("Provider tool timed out", "provider_timeout")
        } catch (e: Exception) {
            ToolExecutionResult.technicalFailure(e.message ?: e.javaClass.simpleName, "provider_bridge_error")
        } finally {
            pendingResponses.remove(id)
        }
    }

    override suspend fun close() {
        session.close()
    }

    private suspend fun handleMessage(text: String) {
        val message = runCatching { rpcJson.parseToJsonElement(text).jsonObject }.getOrElse {
            logging.logToError("Invalid provider JSON-RPC message: ${it.message}")
            return
        }
        val method = message["method"]?.jsonPrimitive?.contentOrNull
        if (method == null) {
            completeResponse(message)
            return
        }
        val id = message["id"]
        val params = message["params"] as? JsonObject ?: JsonObject(emptyMap())
        when (method) {
            "provider/register" -> handleProviderRegister(id, params)
            "tool/register" -> handleToolRegister(id, params)
            "tool/unregister" -> handleToolUnregister(id, params)
            else -> sendError(id, "method_not_found", "Unknown provider bridge method: $method")
        }
    }

    private fun completeResponse(message: JsonObject) {
        val id = message["id"]?.idString() ?: return
        pendingResponses.remove(id)?.complete(message)
    }

    private suspend fun handleProviderRegister(id: JsonElement?, params: JsonObject) {
        val protocolVersion = params["protocolVersion"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: PROVIDER_PROTOCOL_VERSION
        if (protocolVersion != PROVIDER_PROTOCOL_VERSION) {
            sendError(id, "unsupported_protocol", "Unsupported provider protocol version")
            return
        }
        val provider = params["provider"] as? JsonObject
        if (provider == null) {
            sendError(id, "invalid_params", "Missing provider metadata")
            return
        }
        val providerId = provider["id"]?.jsonPrimitive?.contentOrNull
        val displayName = provider["displayName"]?.jsonPrimitive?.contentOrNull
        val version = provider["version"]?.jsonPrimitive?.contentOrNull
        if (providerId.isNullOrBlank() || displayName.isNullOrBlank() || version.isNullOrBlank()) {
            sendError(id, "invalid_params", "Missing provider id, displayName, or version")
            return
        }
        this.providerId = providerId
        val token = params["token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val tools = (params["tools"] as? JsonArray)?.mapNotNull { it.toProviderToolRegistration() } ?: emptyList()
        val result = registry.registerProvider(providerId, displayName, version, token, tools, this)
        sendResult(id, buildJsonObject {
            put("status", result.status)
            put("message", result.message)
            result.token?.let { put("token", it) }
            put("tools", buildJsonArray {
                result.tools.forEach { tool ->
                    add(buildJsonObject {
                        put("toolId", tool.toolId)
                        put("name", tool.name)
                        put("accepted", tool.accepted)
                        tool.reason?.let { put("reason", it) }
                    })
                }
            })
        })
        if (result.status == "rejected") session.close()
    }

    private suspend fun handleToolRegister(id: JsonElement?, params: JsonObject) {
        if (providerId.isBlank()) {
            sendError(id, "provider_not_registered", "Provider must register before tools")
            return
        }
        val tool = params.toProviderToolRegistration()
        if (tool == null) {
            sendError(id, "invalid_params", "Invalid tool descriptor")
            return
        }
        val result = registry.registerProviderTool(providerId, tool)
        sendResult(id, buildJsonObject {
            put("toolId", result.toolId)
            put("name", result.name)
            put("accepted", result.accepted)
            result.reason?.let { put("reason", it) }
        })
    }

    private suspend fun handleToolUnregister(id: JsonElement?, params: JsonObject) {
        if (providerId.isBlank()) {
            sendError(id, "provider_not_registered", "Provider must register before unregistering tools")
            return
        }
        val name = params["name"]?.jsonPrimitive?.contentOrNull
        if (name.isNullOrBlank()) {
            sendError(id, "invalid_params", "Missing tool name")
            return
        }
        val removed = registry.unregisterProviderTool(providerId, name)
        sendResult(id, buildJsonObject { put("removed", removed) })
    }

    private suspend fun sendNotification(method: String, params: JsonObject) {
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        })
    }

    private suspend fun sendResult(id: JsonElement?, result: JsonObject) {
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            put("result", result)
        })
    }

    private suspend fun sendError(id: JsonElement?, code: String, message: String) {
        send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id ?: JsonNull)
            put("error", buildJsonObject {
                put("code", code)
                put("message", message)
            })
        })
    }

    private suspend fun send(message: JsonObject) {
        session.send(Frame.Text(rpcJson.encodeToString(JsonObject.serializer(), message)))
    }
}

private fun JsonElement.toProviderToolRegistration(): ProviderToolRegistration? {
    val obj = this as? JsonObject ?: return null
    return obj.toProviderToolRegistration()
}

private fun JsonObject.toProviderToolRegistration(): ProviderToolRegistration? {
    val name = this["name"]?.jsonPrimitive?.contentOrNull ?: return null
    val description = this["description"]?.jsonPrimitive?.contentOrNull ?: return null
    val inputSchema = this["inputSchema"] as? JsonObject ?: return null
    return ProviderToolRegistration(name, description, inputSchema)
}

private fun JsonElement.idString(): String = when (this) {
    is JsonPrimitive -> content
    else -> toString()
}
