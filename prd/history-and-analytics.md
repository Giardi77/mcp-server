# History and Analytics PRD

## Purpose

History answers: “What MCP tool calls did the agent make?”

Analytics answers: “How much has MCP tooling been used in this project?”

They are related but separate. History can be flushed; analytics are lifetime project stats and are not reset.

## History scope

- One row per MCP `tools/call`.
- Store full raw JSON input exactly as MCP client sent it.
- Store full agent-visible output exactly as agent saw it.
- Store output after credential filtering or other output transformations already applied for the agent.
- Store input before normalization/transformation.
- Store disabled-tool attempts.
- Store provider-unavailable/unapproved technical failures.
- Store technical failures.

History write happens after execution only.

If history write fails:

- Tool result still returns to MCP client.
- Log to Burp error output only.
- Do not show banner.

Therefore History is not guaranteed complete.

## Event object

Detail pane displays one beautified JSON event object.

Shape:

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

Fields:

- `id`: project-scoped monotonic numeric ID.
- `timestamp`: UTC ISO-8601 string.
- `toolId`: stable ID at call time.
- `toolName`: MCP-visible name at call time.
- `providerId`: stable provider ID, or `core`.
- `providerName`: display name at call time, or `Core`.
- `status`: `success` or `technical_failure`.
- `durationMs`: execution duration.
- `inputSizeBytes`: UTF-8 byte length of serialized input JSON.
- `outputSizeBytes`: UTF-8 byte length of serialized output JSON.
- `input`: raw JSON arguments.
- `output`: unwrapped agent-visible JSON object.

No `mcpIsError` field in v1.
No MCP client/session/transport info in v1.
No provider SDK protocol version in v1.

Technical failure output:

```json
{
  "status": "technical_failure",
  "output": {
    "error": "Invalid regex",
    "code": "invalid_regex"
  }
}
```

## History UI behavior

- Horizontal split: list left, detail right.
- Selecting a row updates detail immediately.
- Infinite scroll newest first.
- Metadata-only columns.
- Tool filter grouped by provider with multi-select checklist.
- Filter defaults to all tools selected and is session-only.
- Column visibility preferences are global.

## Flush history

- Button in History toolbar.
- Destructive styling.
- Requires confirmation.
- Confirmation states lifetime analytics are not reset.
- Removes chunks and metadata index immediately.
- Does not reset row ID counter.
- Does not reset analytics.

## Storage warning

- Trigger popup at each additional GiB of stored history footprint.
- OK-only popup.
- Popup text says GiB.
- Threshold state persisted per project.

## Analytics

Analytics are separate counters in project storage.

Dashboard v1 shows:

- Total calls.
- Technical failures.
- Three most-called tools.
- History row count.
- Approximate stored size.

Definitions:

- Total calls: enabled tool executions only, incremented after execution.
- Technical failures: enabled tool executions ending in technical failure, incremented after execution.
- Most-called tools: based on enabled executed calls only.
- Disabled-tool attempts: History-only, do not increment counters.
- Provider unapproved/revoked/unavailable stale calls: technical failures and increment technical failure counter according to prior decision.

Counters increment even if History write fails.

No Reset analytics action in v1.

## Stored display metadata

History rows store display metadata at call time:

- tool ID and tool name,
- provider ID and provider display name.

If a provider/tool is later renamed/unloaded/revoked, old rows remain readable.

History filter uses current tool labels backed by stable IDs, but detail JSON preserves historical name at call time.
