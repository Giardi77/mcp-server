# Glossary

Use these terms consistently across implementation, docs, UI, and tests.

## MCP extension

This fork of the Burp Suite MCP Server extension. It owns the MCP server, core tools, Dashboard, History, provider bridge, and provider approval state.

## Core tool

A tool implemented directly by the MCP extension. Current core tools come from the existing `registerTools(...)` implementation. Core visible tool names stay exactly as they are today.

Core stable tool ID format:

```text
core.<toolName>
```

Example:

```text
core.url_encode
```

## Provider

An approved or pending external tool source connected through the provider SDK. In v1 the intended provider is another Burp extension, but the bridge cannot cryptographically prove that a localhost connection is a Burp extension.

Provider identity is declared by the provider and approved by the user.

Provider metadata:

- `providerId`
- `displayName`
- `version`

Provider IDs are lowercase reverse-DNS style with maximum length 128.

## Provider tool

A tool declared by a provider over the provider bridge. Provider tool handlers execute on the provider extension side, not inside the MCP extension.

Provider stable tool ID format:

```text
ext.<providerId>.<toolName>
```

Example:

```text
ext.com.example.scanner.scan_target
```

Changing a provider tool name changes its stable tool ID and is treated as a new tool. Previous enablement and analytics do not carry over.

## MCP-visible tool name

The `name` exposed through MCP `tools/list` and used in `tools/call`. Names must be globally unique across core tools and all known provider tools. Names use strict MCP-compatible validation and a max length of 64.

Provider docs should recommend prefixing visible names, but prefixing is a convention, not a requirement.

## Tool registry

The MCP extension module that stores known tools, filters advertised tools, routes calls, records enablement state, enforces collisions, emits `tools/list_changed`, and wraps tool execution with analytics/history hooks.

## Provider bridge

The localhost WebSocket JSON-RPC 2.0 transport used by the provider SDK to connect to the MCP extension. It uses the MCP server port plus a fixed offset, for example MCP `9876` and bridge `9877`.

## Provider SDK

A separate Gradle module that third-party Burp extensions depend on. It provides a Java-first API that hides the WebSocket bridge. It requires `MontoyaApi`.

## History

Project-contained tool call history. It stores one row per MCP `tools/call`, with full raw JSON input and full agent-visible output. It is a convenience/audit aid, not a guaranteed compliance ledger, because history writes are best-effort after execution.

## Lifetime analytics

Project-contained counters updated after enabled tool execution. Analytics are separate from History and are not reset when History is flushed.

## Technical failure

A tool call failure caused by implementation/runtime/transport/schema problems: thrown exceptions, provider bridge errors, invalid regex, invalid pagination arguments, schema validation failure, timeout, serialization failures, or Burp API failures.

Technical failures set MCP `CallToolResult.isError = true` and increment the technical failure counter.

## Policy denial

A tool call that is intentionally denied by user/security policy, such as disabled core/provider tools or HTTP request approval denial. Policy denials return `isError = false` and a JSON object explaining the denial.

## Unwrapped data object

The JSON object returned to the MCP agent as text content. Internally tools may use a `{ result, data }` model, but the agent sees only the contents of `data`.
