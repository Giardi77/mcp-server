# Burp Suite MCP Server Fork

This fork turns the Burp MCP extension into a small MCP control suite for Burp users and local extension providers.

## What this fork adds

- Tabbed `MCP` suite tab: Dashboard, History, and offline Docs.
- Tool enable/disable controls with immediate `tools/list_changed` notifications while the server is running.
- All core tools return agent-visible JSON object text.
- Standard pagination for core history/list tools.
- Project-contained MCP tool History with full raw inputs and full agent-visible outputs.
- Lifetime project analytics that are not reset by flushing History.
- Localhost provider bridge and Java-first provider SDK module for other Burp extensions.

## Build and install

Prerequisites: Java 21 and Gradle wrapper support.

```bash
git clone https://github.com/Giardi77/mcp-server.git
cd mcp-server
./gradlew embedProxyJar
```

Load `build/libs/burp-mcp-all.jar` in Burp Suite as a Java extension.

## Configure an MCP client

1. Open the Burp `MCP` suite tab.
2. Enable the MCP server on the Dashboard.
3. Use the configured host/port, default `http://127.0.0.1:9876`.
4. For stdio-only clients, use the packaged proxy JAR with `--sse-url http://127.0.0.1:9876`.

The provider bridge listens on the MCP port plus one, default `127.0.0.1:9877`, while the MCP server is running.

## Detailed docs

- [User setup](docs/user-setup.md)
- [Tool output contract](docs/tool-output-contract.md)
- [Pagination](docs/pagination.md)
- [Provider SDK](docs/provider-sdk.md)
- [History and analytics](docs/history-and-analytics.md)
- [Security and trust model](docs/security.md)

## Important data warning

History stores full raw MCP tool inputs and full agent-visible outputs in the Burp project. Project files may therefore contain credentials, cookies, HTTP traffic, configuration JSON, and provider data. Use the History tab's Flush action before sharing a project when needed.
