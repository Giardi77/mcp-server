# Provider Bridge PRD

## Purpose

The provider bridge lets external providers expose MCP tools through this MCP extension even though Montoya does not provide a supported inter-extension object lookup or service registry.

The bridge is hidden behind the provider SDK for extension authors.

## Transport

- WebSocket over localhost.
- JSON-RPC 2.0 messages.
- Provider SDK connects outbound to MCP extension provider bridge.
- One connection per provider.

## Port

Provider bridge port = MCP server configured port + fixed offset.

Example:

- MCP server: `127.0.0.1:9876`
- provider bridge: `127.0.0.1:9877`

The exact offset should be a named constant.

If bridge port is taken:

- Provider bridge startup fails.
- Core MCP server still starts/runs.
- Dashboard shows provider registration unavailable.
- Burp logger records the error.

## Lifecycle

- Bridge is active only when MCP server is enabled/running.
- If MCP server is stopped, provider SDK registration fails/logs.
- No automatic retry in SDK v1.
- Provider records remain visible in Dashboard when bridge is down.

## Authentication and approval

### Initial connection without token

Provider sends `provider/register` without token or with unknown token.

If not approved:

- MCP extension records pending provider globally.
- Response status is pending.
- WebSocket remains open.
- Provider tools are not advertised/callable.

Example response:

```json
{
  "jsonrpc": "2.0",
  "id": 1,
  "result": {
    "status": "pending",
    "message": "Awaiting user approval"
  }
}
```

### Approval

When user approves provider in Dashboard:

- MCP extension generates high-entropy bearer token.
- Token stored globally in MCP extension preferences as part of provider state.
- Token sent over existing pending WebSocket connection.
- SDK stores token in provider extension preferences.

Example notification:

```json
{
  "jsonrpc": "2.0",
  "method": "provider/approved",
  "params": {
    "token": "...",
    "providerId": "com.example.provider"
  }
}
```

### Reconnect with token

Provider reconnects with:

- provider ID,
- protocol version,
- bearer token,
- current metadata,
- current tool descriptors.

If token valid:

- Accept automatically.
- Update display name/version/tool list metadata.
- New tools enabled by default unless previous state exists.

Wrong token:

- Reject and log.

Revoked provider:

- Reject until approved again.

## JSON-RPC methods

### `provider/register`

Initial bulk registration.

Params:

```json
{
  "protocolVersion": 1,
  "provider": {
    "id": "com.example.provider",
    "displayName": "Example Provider",
    "version": "1.0.0"
  },
  "token": "optional-existing-token",
  "tools": [
    {
      "name": "example_scan",
      "description": "Runs example scan",
      "inputSchema": { "type": "object", "properties": {} }
    }
  ]
}
```

Response status examples:

- `approved`
- `pending`
- `rejected`

Include per-tool validation/collision results.

### `tool/register`

Dynamic tool descriptor registration after provider connection.

Reject only invalid/colliding tool.

### `tool/unregister`

Dynamic tool removal.

Should emit tool-list changed notification if the tool was advertised.

### `tool/call`

Sent by MCP extension to provider SDK.

Params:

```json
{
  "callId": 123,
  "toolName": "example_scan",
  "arguments": { }
}
```

Provider returns a JSON object data result:

```json
{
  "jsonrpc": "2.0",
  "id": 123,
  "result": {
    "data": { "message": "ok" }
  }
}
```

If handler throws, provider/SDK returns an error response or error object; MCP extension maps to technical failure.

## Concurrency

- Calls are serialized per provider.
- Calls to different providers can run concurrently.
- Core tool calls are not serialized with provider calls.

## Timeout

- Provider tool timeout configurable in Dashboard.
- Default 60 seconds.
- Provider tools only in v1.

Timeout result:

- MCP `isError=true`.
- Agent sees:

```json
{
  "error": "Provider tool timed out",
  "code": "provider_timeout"
}
```

## Validation

Bridge validates:

- Provider ID format.
- Tool name format and length.
- Input schema validity.
- Global name collisions.
- Token status.

MCP extension validates tool arguments against input schema before sending `tool/call` to provider.

## Non-goals v1

- No cryptographic proof that provider is a Burp extension.
- No Diffie-Hellman/keypair/mTLS.
- No streaming tool output.
- No automatic SDK reconnect.
- No process origin display in approval UI.
