# Tool Registry PRD

## Purpose

The tool registry is the central module that makes tool management deep rather than scattering checks through individual tools and UI panels.

It owns:

- Tool descriptors.
- Stable IDs.
- Provider grouping.
- Enable/disable state.
- Advertised tool filtering.
- Name collision rules.
- Provider states.
- Tool execution routing.
- Immediate list-changed notifications.
- Execution wrapping for history and analytics.

## Tool descriptor

A descriptor should include at least:

- `toolId`
- `providerId`
- `providerDisplayName`
- `name` (MCP-visible)
- `description`
- `inputSchema`
- source/type: core or provider
- live/availability state
- rejection state/reason if invalid/colliding

No optional title in v1.

## Stable IDs

Core:

```text
core.<toolName>
```

Provider:

```text
ext.<providerId>.<toolName>
```

Provider tool rename means new tool ID. Previous enabled state and analytics do not carry over.

## MCP-visible names

Names must be globally unique across:

- core tools,
- live provider tools,
- approved unavailable provider tools,
- revoked provider tools unless advanced cleanup removed the record,
- disabled tools.

Core names are always reserved and never releasable.

Validation:

- Strict MCP-compatible names.
- Max length 64.
- No auto-normalization.

Provider docs should recommend prefixes, but the registry does not require them.

## Provider IDs

Provider ID validation:

- Reverse-DNS style.
- Lowercase only.
- Max length 128.

Duplicate provider ID:

- Reject the second provider.
- Log to Burp logger.

## Enablement

Defaults:

- New tools enabled by default.
- Previous state restored by stable tool ID.

Storage:

- Enablement is global user-level state in MCP extension `preferences()`.

Behavior:

- Disabled tools do not appear in `tools/list`.
- Disabled known tools still reserve names.
- Enable/disable is allowed while server stopped.
- If server running, changes apply immediately and emit `notifications/tools/list_changed`.

Stale disabled call response:

```json
{
  "allowed": false,
  "code": "tool_disabled",
  "reason": "Tool disabled by user"
}
```

MCP `isError=false`.

Disabled attempts:

- Logged in History.
- Do not increment Dashboard counters.

## Provider states

### Pending

- Provider requested approval.
- May include tool descriptors.
- Not advertised.
- Does not reserve names globally.
- Persisted globally even if disconnected.

### Approved/live

- Valid token and connected.
- Approved tools can be advertised if enabled and non-colliding.

### Approved/unavailable

- Approved provider not connected.
- Tools not advertised.
- Known tools visible in Dashboard.
- Old tool names reserve names.

### Revoked

- Token invalidated.
- Re-approval required.
- Per-tool enabled states preserved.
- Old tool names reserve names until advanced cleanup.

## Collision handling

- Collisions reject only the colliding tool, not the provider.
- Rejected tools remain visible in Dashboard with reason.
- Rejected tools are not automatically retried if collision disappears.
- Provider must re-register/update descriptor.
- Collisions with disabled/unavailable/revoked known tools still count according to name reservation rules.

## Advertised tools

A tool appears in MCP `tools/list` only if:

- descriptor is valid,
- name is non-colliding,
- provider is core or approved/live,
- tool is enabled,
- provider tool is currently connected/available.

Provider pending/revoked/unavailable tools are not advertised.

## Calling unavailable/unapproved provider tools

If a stale MCP client calls a provider tool whose provider is unapproved/revoked/no longer authenticated:

- Return MCP `isError=true`.
- Agent-visible output:

```json
{
  "error": "Provider is not approved",
  "code": "provider_unapproved"
}
```

or appropriate code such as `provider_unavailable`.

- Log in History as `technical_failure`.
- Increment technical failure counter.

## MCP notifications

Change server capability from current `tools.listChanged = false` to true.

When available tool set changes:

- tool enabled/disabled,
- provider connects/disconnects,
- provider approved/revoked,
- tool registered/unregistered,
- collision resolved/reintroduced,

send MCP notification:

```json
{
  "jsonrpc": "2.0",
  "method": "notifications/tools/list_changed"
}
```

Document that stale/noncompliant clients may need reconnect, but server behavior should be immediate.
