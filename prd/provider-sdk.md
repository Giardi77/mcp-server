# Provider SDK PRD

## Purpose

The provider SDK gives Burp extension authors a simple Java-first API for registering MCP tools with this MCP extension. It hides the localhost WebSocket bridge and token lifecycle.

## Packaging

- Separate Gradle module in the same repo.
- Publishable jar in the future.
- Depends on Montoya API as `compileOnly`.
- Uses Jackson `JsonNode` for JSON model.

## Public API direction

Java-first base API, Kotlin convenience extensions later.

Minimal shape:

```java
McpProvider provider = McpProvider.register(
    montoyaApi,
    "com.example.myextension",
    "My Extension",
    "1.0.0"
);

provider.tool(
    "my_scan",
    "Runs my scan",
    inputSchemaJsonNode,
    arguments -> {
        ObjectNode result = mapper.createObjectNode();
        result.put("message", "done");
        return result;
    }
);
```

Required fields:

- `MontoyaApi api`
- provider ID
- provider display name
- provider version
- tool name
- tool description
- tool input schema (`JsonNode`)
- handler returning object `JsonNode`

No title support in v1.
No author/vendor support in v1.
No capability declarations in v1.

## MontoyaApi requirement

SDK registration requires `MontoyaApi` so it can:

- store bearer token in provider extension `api.persistence().preferences()`,
- log SDK errors using Burp logging,
- register unload cleanup handler,
- align SDK usage with Burp extension lifecycle.

This does not cryptographically prove provider identity.

## Token storage

- SDK stores bearer token in provider extension `preferences()`.
- Preferences survive Burp restarts/reloads.
- Preferences are not a credential vault; treat token as ordinary persisted config.
- Do not store provider token in project `extensionData()`.

## Connection behavior

v1 behavior:

- Attempt registration once when `register(...)` is called.
- If MCP bridge unavailable, log and fail silently from user perspective.
- No automatic retry in v1.
- `register(...)` is idempotent for the same provider ID.

Future:

- Automatic retry with backoff may be added later.

## Pending approval

If provider is pending:

- SDK connection may remain open.
- SDK receives approval notification with token.
- SDK stores token and continues.

If pending provider disconnected before approval:

- Pending record remains in MCP extension.
- On next registration attempt, token/status can be delivered.

## Handler contract

Handlers receive validated JSON arguments as `JsonNode`.

Handlers must return a JSON object `JsonNode`.

SDK validates returned node:

- If object: send as data.
- If non-object: treat as handler error.

Successful provider result internally:

```json
{
  "result": true,
  "data": {
    "providerDefined": "value"
  }
}
```

Agent sees only the unwrapped data object:

```json
{
  "providerDefined": "value"
}
```

## Error handling

If provider handler throws:

- MCP extension returns MCP `isError=true`.
- Agent sees unwrapped error object:

```json
{
  "error": "...",
  "code": "provider_exception"
}
```

Technical failures include:

- handler exceptions,
- non-object return,
- schema validation failure,
- serialization failure,
- timeout,
- bridge disconnect.

Policy denials are not SDK-specific in v1.

## Dynamic tools

SDK supports:

- initial bulk tool descriptors through `provider/register`,
- later `tool/register`,
- later `tool/unregister`.

Both provider-level and tool-level handles are desired conceptually:

- Provider unregister removes all provider tools.
- Tool unregister removes one tool.

The public v1 API can expose handles if implementation cost is reasonable; otherwise the protocol must still support dynamic methods for future compatibility.

## Validation exposed to authors

SDK should validate obvious local mistakes before sending:

- provider ID lowercase reverse-DNS-ish, max 128,
- tool name strict MCP-compatible, max 64,
- returned data is object.

MCP extension remains authoritative for:

- approval,
- collisions,
- schema validity,
- argument validation,
- enabled/disabled state.

## Non-goals v1

- No Kotlin-only API.
- No generic non-Burp local provider SDK.
- No OS keychain/token encryption.
- No streaming/progress events.
- No full MCP `CallToolResult` exposure to provider authors.
- No provider-declared capabilities.
