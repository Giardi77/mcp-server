# History and analytics

History answers "what did the agent do?" Analytics answer "how much has MCP tooling been used in this project?"

## History

- One row is appended after each MCP `tools/call` for successful calls, technical failures, and disabled-tool attempts.
- Rows store full raw JSON arguments and full agent-visible JSON output.
- Rows are project-contained in Burp `extensionData()`.
- Full event rows are stored as gzip-compressed JSON chunks of 100 rows.
- A separate uncompressed metadata index supports the History table and filtering.
- Row IDs are project-scoped monotonic numbers and do not reset on Flush.
- If History append fails, the tool result still returns and the error is logged to Burp error output.

History detail shape:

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
  "input": {"content":"hello world"},
  "output": {"encoded":"hello%20world"}
}
```

`status` is `success` or `technical_failure`. Policy denials display as `success`.

## Flush

Flush removes compressed chunks and the metadata index immediately. It does not reset lifetime analytics or the next row ID.

## Analytics

Analytics are lifetime project counters in project storage:

- Total enabled tool executions.
- Technical failures for enabled tool executions.
- Per-tool call counts and technical failures.
- Top three most-called tools on Dashboard.

Disabled-tool attempts are History-only and do not increment analytics.

## Storage warning

The extension shows an OK-only popup when stored History footprint crosses each additional binary GiB threshold. The Dashboard size display uses decimal MB/GB.
