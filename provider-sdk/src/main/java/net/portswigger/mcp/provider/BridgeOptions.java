package net.portswigger.mcp.provider;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

public final class BridgeOptions {
    public static final int DEFAULT_MCP_PORT = 9876;
    public static final int PROVIDER_BRIDGE_PORT_OFFSET = 1;
    public static final String DEFAULT_PATH = "/provider";

    private final URI uri;
    private final Duration connectTimeout;

    private BridgeOptions(URI uri, Duration connectTimeout) {
        this.uri = Objects.requireNonNull(uri, "uri");
        this.connectTimeout = Objects.requireNonNull(connectTimeout, "connectTimeout");
    }

    public static BridgeOptions defaults() {
        return forMcpPort(DEFAULT_MCP_PORT);
    }

    public static BridgeOptions forMcpPort(int mcpPort) {
        return new BridgeOptions(URI.create("ws://127.0.0.1:" + (mcpPort + PROVIDER_BRIDGE_PORT_OFFSET) + DEFAULT_PATH), Duration.ofSeconds(5));
    }

    public static BridgeOptions forUri(URI uri) {
        return new BridgeOptions(uri, Duration.ofSeconds(5));
    }

    public BridgeOptions withConnectTimeout(Duration timeout) {
        return new BridgeOptions(uri, timeout);
    }

    public URI uri() {
        return uri;
    }

    public Duration connectTimeout() {
        return connectTimeout;
    }
}
