package net.portswigger.mcp

import burp.api.montoya.MontoyaApi
import io.modelcontextprotocol.kotlin.sdk.server.ServerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.ktor.server.sse.sse
import io.modelcontextprotocol.kotlin.sdk.Implementation
import io.modelcontextprotocol.kotlin.sdk.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.SseServerTransport
import net.portswigger.mcp.bridge.ProviderBridgeServer
import net.portswigger.mcp.config.McpConfig
import net.portswigger.mcp.registry.ToolRegistry
import net.portswigger.mcp.storage.GlobalToolStateStore
import net.portswigger.mcp.storage.ProjectAnalyticsStore
import net.portswigger.mcp.storage.ProjectHistoryStore
import net.portswigger.mcp.tools.registerCoreTools
import java.net.URI
import java.util.concurrent.ExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class KtorServerManager(
    private val api: MontoyaApi,
    private val registryProvider: ((McpConfig) -> ToolRegistry)? = null
) : ServerManager {

    private var server: EmbeddedServer<*, *>? = null
    private var providerBridgeServer: ProviderBridgeServer? = null
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun start(config: McpConfig, callback: (ServerState) -> Unit) {
        callback(ServerState.Starting)

        executor.submit {
            try {
                server?.stop(1000, 5000)
                server = null

                val registry = registryProvider?.invoke(config) ?: ToolRegistry(
                    globalStateStore = GlobalToolStateStore(),
                    historyStore = ProjectHistoryStore(),
                    analyticsStore = ProjectAnalyticsStore(),
                    config = config,
                    logging = api.logging()
                )
                registry.registerCoreTools(api, config)

                val mcpServer = Server(
                    serverInfo = Implementation("burp-suite", "1.1.2"), options = ServerOptions(
                        capabilities = ServerCapabilities(
                            tools = ServerCapabilities.Tools(listChanged = true)
                        )
                    )
                )
                syncServerTools(mcpServer, registry)
                registry.addChangeListener { syncServerTools(mcpServer, registry) }
                val transports = ConcurrentHashMap<String, SseServerTransport>()
                val boundSessions = ConcurrentHashMap.newKeySet<ServerSession>()
                fun bindKnownSessions() {
                    reflectedSessions(mcpServer).forEach { session ->
                        if (boundSessions.add(session)) {
                            registry.bindSession(session)
                        }
                    }
                }
                mcpServer.onConnect { bindKnownSessions() }
                mcpServer.onInitialized { bindKnownSessions() }

                server = embeddedServer(Netty, port = config.port, host = config.host) {
                    install(SSE)
                    install(CORS) {
                        allowHost("localhost:${config.port}")
                        allowHost("127.0.0.1:${config.port}")

                        allowMethod(HttpMethod.Get)
                        allowMethod(HttpMethod.Post)

                        allowHeader(HttpHeaders.ContentType)
                        allowHeader(HttpHeaders.Accept)
                        allowHeader("Last-Event-ID")

                        allowCredentials = false
                        allowNonSimpleContentTypes = true
                        maxAgeInSeconds = 3600
                    }

                    intercept(ApplicationCallPipeline.Call) {
                        val origin = call.request.header("Origin")
                        val host = call.request.header("Host")
                        val referer = call.request.header("Referer")
                        val userAgent = call.request.header("User-Agent")

                        if (origin != null && !isValidOrigin(origin)) {
                            api.logging().logToOutput("Blocked DNS rebinding attack from origin: $origin")
                            call.respond(HttpStatusCode.Forbidden)
                            return@intercept
                        } else if (isBrowserRequest(userAgent)) {
                            api.logging().logToOutput("Blocked browser request without Origin header")
                            call.respond(HttpStatusCode.Forbidden)
                            return@intercept
                        }

                        if (host != null && !isValidHost(host, config.port)) {
                            api.logging().logToOutput("Blocked DNS rebinding attack from host: $host")
                            call.respond(HttpStatusCode.Forbidden)
                            return@intercept
                        }

                        if (referer != null && !isValidReferer(referer)) {
                            api.logging().logToOutput("Blocked suspicious request from referer: $referer")
                            call.respond(HttpStatusCode.Forbidden)
                            return@intercept
                        }

                        call.response.header("X-Frame-Options", "DENY")
                        call.response.header("X-Content-Type-Options", "nosniff")
                        call.response.header("Referrer-Policy", "same-origin")
                        call.response.header("Content-Security-Policy", "default-src 'none'")
                    }

                    routing {
                        sse {
                            val transport = SseServerTransport("", this)
                            transports[transport.sessionId] = transport
                            transport.onClose { transports.remove(transport.sessionId) }
                            CoroutineScope(Dispatchers.IO).launch {
                                repeat(200) {
                                    bindKnownSessions()
                                    delay(10)
                                }
                            }
                            mcpServer.connect(transport)
                        }
                        post {
                            val sessionId = call.request.queryParameters["sessionId"]
                            if (sessionId == null) {
                                call.respond(HttpStatusCode.BadRequest, "sessionId query parameter is not provided")
                                return@post
                            }
                            val transport = transports[sessionId]
                            if (transport == null) {
                                call.respond(HttpStatusCode.NotFound, "Session not found")
                                return@post
                            }
                            transport.handlePostMessage(call)
                        }
                    }
                }.apply {
                    start(wait = false)
                }

                providerBridgeServer?.stop()
                providerBridgeServer = ProviderBridgeServer(registry, api.logging()).also { bridge ->
                    runCatching { bridge.start(config.host, config.port) }
                        .onFailure { error ->
                            registry.setBridgeUnavailable(error)
                            api.logging().logToError("Provider bridge failed to start: ${error.message}", error)
                        }
                }

                api.logging().logToOutput("Started MCP server on ${config.host}:${config.port}")
                callback(ServerState.Running)

            } catch (e: Exception) {
                api.logging().logToError(e)
                callback(ServerState.Failed(e))
            }
        }
    }

    override fun stop(callback: (ServerState) -> Unit) {
        callback(ServerState.Stopping)

        executor.submit {
            try {
                providerBridgeServer?.stop()
                providerBridgeServer = null
                server?.stop(1000, 5000)
                server = null
                api.logging().logToOutput("Stopped MCP server")
                callback(ServerState.Stopped)
            } catch (e: Exception) {
                api.logging().logToError(e)
                callback(ServerState.Failed(e))
            }
        }
    }

    override fun shutdown() {
        providerBridgeServer?.stop()
        providerBridgeServer = null
        server?.stop(1000, 5000)
        server = null

        executor.shutdown()
        executor.awaitTermination(10, TimeUnit.SECONDS)
    }

    private fun isValidOrigin(origin: String): Boolean {
        try {
            val url = URI(origin).toURL()
            val hostname = url.host.lowercase()

            val allowedHosts = setOf("localhost", "127.0.0.1")

            return hostname in allowedHosts
        } catch (_: Exception) {
            return false
        }
    }

    private fun isBrowserRequest(userAgent: String?): Boolean {
        if (userAgent == null) return false

        val userAgentLower = userAgent.lowercase()
        val browserIndicators = listOf(
            "mozilla/", "chrome/", "safari/", "webkit/", "gecko/", "firefox/", "edge/", "opera", "browser"
        )

        return browserIndicators.any { userAgentLower.contains(it) }
    }

    private fun isValidHost(host: String, expectedPort: Int): Boolean {
        try {
            val parts = host.split(":")
            val hostname = parts[0].lowercase()
            val port = if (parts.size > 1) parts[1].toIntOrNull() else null

            val allowedHosts = setOf("localhost", "127.0.0.1")
            if (hostname !in allowedHosts) {
                return false
            }

            if (port != null && port != expectedPort) {
                return false


            }

            return true
        } catch (_: Exception) {
            return false
        }
    }

    private fun isValidReferer(referer: String): Boolean {
        try {
            val url = URI(referer).toURL()
            val hostname = url.host.lowercase()

            val allowedHosts = setOf("localhost", "127.0.0.1")
            return hostname in allowedHosts

        } catch (_: Exception) {
            return false
        }
    }
}

private fun reflectedSessions(server: Server): List<ServerSession> = runCatching {
    val field = Server::class.java.getDeclaredField("sessions")
    field.isAccessible = true
    val value = field.get(server)
    when (value) {
        is Iterable<*> -> value.filterIsInstance<ServerSession>()
        else -> emptyList()
    }
}.getOrDefault(emptyList())

private fun syncServerTools(server: Server, registry: ToolRegistry) {
    val desired = registry.listAdvertisedTools()
    val desiredNames = desired.map { it.name }.toSet()
    server.tools.keys.toList().filterNot { it in desiredNames }.forEach { server.removeTool(it) }
    desired.forEach { descriptor ->
        server.removeTool(descriptor.name)
        server.addTool(
            name = descriptor.name,
            description = descriptor.description,
            inputSchema = descriptor.inputSchema
        ) { request ->
            registry.handleCall(request)
        }
    }
}
