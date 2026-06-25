package net.portswigger.mcp.provider;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.persistence.Preferences;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

public final class McpProvider implements AutoCloseable {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern PROVIDER_ID = Pattern.compile("^[a-z0-9]+(\\.[a-z0-9][a-z0-9-]*)+$");
    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Map<String, McpProvider> PROVIDERS = new ConcurrentHashMap<>();

    private final MontoyaApi api;
    private final String providerId;
    private final String displayName;
    private final String version;
    private final BridgeOptions bridgeOptions;
    private final Preferences preferences;
    private final Map<String, ToolRegistration> tools = new ConcurrentHashMap<>();
    private final AtomicLong requestIds = new AtomicLong(1);

    private volatile WebSocket webSocket;
    private volatile boolean connected;

    public static McpProvider register(MontoyaApi api, String providerId, String displayName, String version) {
        return register(api, providerId, displayName, version, BridgeOptions.defaults());
    }

    public static McpProvider register(MontoyaApi api, String providerId, String displayName, String version, BridgeOptions bridgeOptions) {
        Objects.requireNonNull(api, "api");
        validateProviderId(providerId);
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(bridgeOptions, "bridgeOptions");
        return PROVIDERS.computeIfAbsent(providerId, id -> new McpProvider(api, id, displayName, version, bridgeOptions));
    }

    private McpProvider(MontoyaApi api, String providerId, String displayName, String version, BridgeOptions bridgeOptions) {
        this.api = api;
        this.providerId = providerId;
        this.displayName = displayName;
        this.version = version;
        this.bridgeOptions = bridgeOptions;
        this.preferences = api.persistence().preferences();
        api.extension().registerUnloadingHandler(this::close);
        connectOnce();
    }

    public McpProvider tool(String name, String description, JsonNode inputSchema, McpToolHandler handler) {
        validateToolName(name);
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(handler, "handler");
        if (inputSchema == null || !inputSchema.isObject()) {
            throw new IllegalArgumentException("inputSchema must be a JSON object");
        }
        ToolRegistration registration = new ToolRegistration(name, description, inputSchema, handler);
        tools.put(name, registration);
        if (connected) {
            sendToolRegister(registration);
        }
        return this;
    }

    @Override
    public void close() {
        connected = false;
        WebSocket socket = webSocket;
        webSocket = null;
        if (socket != null) {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "extension unloaded");
        }
        PROVIDERS.remove(providerId, this);
    }

    private void connectOnce() {
        try {
            HttpClient client = HttpClient.newBuilder()
                .connectTimeout(bridgeOptions.connectTimeout())
                .build();
            webSocket = client.newWebSocketBuilder()
                .connectTimeout(bridgeOptions.connectTimeout())
                .buildAsync(bridgeOptions.uri(), new Listener())
                .get(bridgeOptions.connectTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            api.logging().logToOutput("MCP provider bridge unavailable for " + providerId + ": " + e.getMessage());
        }
    }

    private void sendProviderRegister() {
        ObjectNode params = MAPPER.createObjectNode();
        params.put("protocolVersion", 1);
        ObjectNode provider = params.putObject("provider");
        provider.put("id", providerId);
        provider.put("displayName", displayName);
        provider.put("version", version);
        String token = preferences.getString(tokenKey());
        if (token != null && !token.isBlank()) {
            params.put("token", token);
        }
        ArrayNode toolArray = params.putArray("tools");
        for (ToolRegistration tool : tools.values()) {
            toolArray.add(tool.toJson());
        }
        sendRequest("provider/register", params);
    }

    private void sendToolRegister(ToolRegistration tool) {
        sendRequest("tool/register", tool.toJson());
    }

    private void sendRequest(String method, ObjectNode params) {
        WebSocket socket = webSocket;
        if (socket == null) return;
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", Long.toString(requestIds.getAndIncrement()));
        request.put("method", method);
        request.set("params", params);
        socket.sendText(request.toString(), true);
    }

    private void sendResult(JsonNode id, ObjectNode result) {
        WebSocket socket = webSocket;
        if (socket == null) return;
        ObjectNode response = MAPPER.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? MAPPER.nullNode() : id);
        response.set("result", result);
        socket.sendText(response.toString(), true);
    }

    private void sendError(JsonNode id, String code, String message) {
        WebSocket socket = webSocket;
        if (socket == null) return;
        ObjectNode response = MAPPER.createObjectNode();
        response.put("jsonrpc", "2.0");
        response.set("id", id == null ? MAPPER.nullNode() : id);
        ObjectNode error = response.putObject("error");
        error.put("code", code);
        error.put("message", message);
        socket.sendText(response.toString(), true);
    }

    private void handleText(String text) {
        try {
            JsonNode message = MAPPER.readTree(text);
            String method = message.path("method").asText(null);
            if (method == null) {
                handleResponse(message);
                return;
            }
            if ("provider/approved".equals(method)) {
                JsonNode params = message.path("params");
                String approvedProviderId = params.path("providerId").asText();
                String token = params.path("token").asText(null);
                if (providerId.equals(approvedProviderId) && token != null) {
                    preferences.setString(tokenKey(), token);
                    api.logging().logToOutput("MCP provider approved: " + providerId);
                }
            } else if ("tool/call".equals(method)) {
                handleToolCall(message.path("id"), message.path("params"));
            }
        } catch (Exception e) {
            api.logging().logToError("MCP provider SDK failed to process bridge message", e);
        }
    }

    private void handleResponse(JsonNode message) {
        JsonNode result = message.path("result");
        if (result.isObject()) {
            String status = result.path("status").asText(null);
            String token = result.path("token").asText(null);
            if ("approved".equals(status) && token != null && !token.isBlank()) {
                preferences.setString(tokenKey(), token);
            }
            if ("pending".equals(status)) {
                api.logging().logToOutput("MCP provider pending approval: " + providerId);
            }
        }
        JsonNode error = message.path("error");
        if (error.isObject()) {
            api.logging().logToError("MCP provider bridge rejected request for " + providerId + ": " + error.path("message").asText());
        }
    }

    private void handleToolCall(JsonNode id, JsonNode params) {
        String toolName = params.path("toolName").asText(null);
        ToolRegistration tool = tools.get(toolName);
        if (tool == null) {
            sendError(id, "tool_not_found", "Provider tool is not registered");
            return;
        }
        try {
            JsonNode result = tool.handler.handle(params.path("arguments"));
            if (result == null || !result.isObject()) {
                sendError(id, "provider_invalid_result", "Provider handler must return a JSON object");
                return;
            }
            ObjectNode wrapper = MAPPER.createObjectNode();
            wrapper.set("data", result);
            sendResult(id, wrapper);
        } catch (Exception e) {
            sendError(id, "provider_exception", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
    }

    private String tokenKey() {
        return "mcp.provider.token." + providerId;
    }

    private static void validateProviderId(String providerId) {
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.length() > 128 || !PROVIDER_ID.matcher(providerId).matches()) {
            throw new IllegalArgumentException("providerId must be lowercase reverse-DNS style and at most 128 characters");
        }
    }

    private static void validateToolName(String name) {
        Objects.requireNonNull(name, "name");
        if (!TOOL_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("tool name must be MCP-compatible and at most 64 characters");
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder partialText = new StringBuilder();

        @Override
        public void onOpen(WebSocket webSocket) {
            connected = true;
            WebSocket.Listener.super.onOpen(webSocket);
            sendProviderRegister();
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partialText.append(data);
            if (last) {
                String text = partialText.toString();
                partialText.setLength(0);
                handleText(text);
            }
            return WebSocket.Listener.super.onText(webSocket, data, last);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            connected = false;
            return WebSocket.Listener.super.onClose(webSocket, statusCode, reason);
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            connected = false;
            api.logging().logToOutput("MCP provider bridge closed for " + providerId + ": " + error.getMessage());
        }
    }

    private final class ToolRegistration {
        private final String name;
        private final String description;
        private final JsonNode inputSchema;
        private final McpToolHandler handler;

        private ToolRegistration(String name, String description, JsonNode inputSchema, McpToolHandler handler) {
            this.name = name;
            this.description = description;
            this.inputSchema = inputSchema;
            this.handler = handler;
        }

        private ObjectNode toJson() {
            ObjectNode node = MAPPER.createObjectNode();
            node.put("name", name);
            node.put("description", description);
            node.set("inputSchema", inputSchema);
            return node;
        }
    }
}
