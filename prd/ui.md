# UI PRD

## Top-level structure

The Burp suite tab remains named `MCP`, but its content changes from one scrollable settings page to a tabbed layout.

Tabs:

1. Dashboard
2. History
3. Docs

## Dashboard

Dashboard owns operational controls and high-level status.

### Dashboard settings

Include current settings from the existing page plus new settings:

- MCP server enable/disable.
- Host/port configuration.
- Existing security/config toggles.
- Core pagination `maxPageSize`, default 20.
- Provider tool timeout, default 60 seconds.

`maxPageSize` applies only to core paginated tools in v1.

Provider timeout applies only to provider tools in v1.

### Tool management table

Tools are grouped by provider/extension.

Groups:

- Core
- One group per provider ID/display name

Rows show:

- Enable/disable toggle.
- MCP-visible tool name.
- Status if needed: live, unavailable, rejected, revoked provider, collision, invalid schema.
- Total call count if available.
- Technical failure count if available.
- Full description available via tooltip/details expandable.

No separate human-readable title in v1. Use MCP tool name as row label.

Users can enable/disable:

- Core tools.
- Live provider tools.
- Unavailable provider tools.
- Tools while MCP server is stopped.

### Provider management

Provider states:

- Pending: connected or previously requested approval, not approved yet.
- Approved/live: connected with valid token.
- Approved/unavailable: approved but not currently connected.
- Revoked: token invalidated, requires approval again.

Pending approval UI shows:

- Provider ID.
- Display name.
- Version.
- Tool names/descriptions.
- Input schemas viewable on demand as beautified JSON.

Provider approval:

- Approving a provider creates/sends bearer token.
- If some tools collide or have invalid schemas, approve the provider but reject those tools individually.
- Rejected tools remain visible with reason.

Provider revoke:

- Invalidates token.
- Provider must be approved again.
- Per-tool enabled states are preserved.

Advanced hidden cleanup:

- Available from a details/advanced menu, not primary UI.
- Removes provider record and releases reserved tool names.
- Use strong confirmation.

### Bridge unavailable warning

If the provider bridge offset port fails to bind:

- Core MCP server can still run.
- Dashboard shows provider registration unavailable.
- Known providers/tools remain visible as unavailable.
- Error is logged to Burp logger.

### Dashboard analytics

Dashboard v1 shows lifetime project stats:

- Total calls.
- Technical failures.
- Three most-called tools.
- History row count.
- Approximate stored history size.

Counters are lifetime project stats:

- They do not reset on Flush history.
- There is no Reset analytics action in v1.
- Total/most-called count enabled tool executions only.
- Disabled-tool attempts are History-only and do not increment counters.

History stored size display uses decimal MB/GB even though popup threshold uses GiB.

## History tab

### Layout

History uses a horizontal split:

- Left: toolbar and infinite-scroll table/list.
- Right: beautified JSON detail pane.

Selecting a row immediately updates the detail pane.

### Toolbar

Top toolbar contains:

- Tools filter dropdown/popover.
- Destructive Flush history button, visually separated.

Flush history:

- Requires confirmation.
- Confirmation says lifetime analytics are not reset.
- Removes compressed chunks and metadata index immediately.

### Tool filter

Filter is a grouped-by-provider multi-select checklist.

- Default: all tools selected.
- Selection is session-only.
- Filter uses stable tool ID internally.
- Labels show current tool name/provider when known.
- Historical rows still show the historical tool name/provider in detail JSON.

### Table columns

Metadata-only table. Default visible columns:

- Timestamp
- Tool name
- Provider
- Status
- Duration
- Input size
- Output size

Column visibility can be shown/hidden and is stored globally.

Status values:

- `success`
- `technical_failure`

Policy denials, including HTTP approval denial and disabled-tool policy responses, display as `success` unless they are technical failures.

### Infinite scroll

- Sort newest first.
- Load rows incrementally.
- Use metadata index for list rendering.
- Detail loads full event from compressed chunk by row ID.

### Detail pane

Detail view is beautified JSON only.

Event shape:

```json
{
  "id": 42,
  "timestamp": "2026-06-22T19:00:00Z",
  "toolId": "core.url_encode",
  "toolName": "url_encode",
  "providerId": "core",
  "providerName": "Core",
  "status": "success",
  "durationMs": 3,
  "inputSizeBytes": 25,
  "outputSizeBytes": 31,
  "input": {
    "content": "hello world"
  },
  "output": {
    "encoded": "hello%20world"
  }
}
```

For technical failures, `output` contains the error object that the agent saw.

No `mcpIsError` field in v1.

## Storage warning popup

When stored history size crosses each additional GiB threshold, show an OK-only popup.

Thresholds:

- 1 GiB
- 2 GiB
- 3 GiB
- etc.

State is persisted per project so the same threshold does not warn repeatedly.

Popup text must say GiB explicitly.

No extra History toolbar storage-size indicator beyond Dashboard analytics.

## Docs tab

Docs tab contains static bundled basic user setup text and a clickable external link to the fork repository.

No live fetching.
No in-app provider SDK docs in v1.
No in-app pagination contract in v1.
