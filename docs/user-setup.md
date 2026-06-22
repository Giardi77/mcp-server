# User setup

1. Build the extension with `./gradlew embedProxyJar`.
2. Load `build/libs/burp-mcp-all.jar` in Burp Suite as a Java extension.
3. Open the `MCP` suite tab.
4. On Dashboard, configure host/port and enable the MCP server.
5. Configure your MCP client to use the server URL, default `http://127.0.0.1:9876`.
6. Use Dashboard to enable/disable tools and approve provider extensions.
7. Use History to inspect full tool inputs and agent-visible JSON outputs.

For stdio-only MCP clients, configure the packaged proxy JAR:

```bash
/path/to/burp/java -jar /path/to/mcp-proxy-all.jar --sse-url http://127.0.0.1:9876
```

If provider SDK extensions are used, keep the MCP server running. The provider bridge uses the MCP port plus one.
