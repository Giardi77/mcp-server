# Decision Log

This is the authoritative decision log for the planned fork.

## Trust and security model

- Treat MCP clients/agents as untrusted.
- Treat installed Burp extensions as trusted enough to request provider registration, but provider exposure to MCP requires manual user approval.
- A localhost provider connection cannot prove it is a Burp extension because Montoya has no supported inter-extension identity/object lookup.
- Provider auth v1 uses a plain bearer token after manual approval.
- Provider approval is global by provider ID.
- Provider token identity is `providerId + token`; display name and version are mutable metadata.
- Bambda work is deferred because the public Montoya API does not support the original desired scope.

## UI layout

- MCP suite tab becomes a tabbed layout with:
  - Dashboard
  - History
  - Docs
- Dashboard contains current settings, tool enable/disable controls, provider approval/management, and analytics.
- History contains a table/list and beautified JSON detail pane.
- Docs contains static bundled basic user setup text and a clickable external fork repo link.

## Dashboard analytics

Dashboard v1 shows:

- Total calls.
- Technical failures.
- Three most-called tools.
- History row count.
- Approximate stored history size.

Analytics are lifetime project stats and are not reset by History flush. There is no Reset analytics action in v1.

## Tool enablement

- New tools are enabled by default.
- Enabled/disabled state is remembered globally by stable tool ID.
- Users can enable/disable individual tools even when the MCP server is stopped.
- Users can enable/disable unavailable provider tools.
- Disabled tools do not appear in `tools/list`.
- Dynamic changes take effect immediately when MCP server is running.
- Server declares `tools.listChanged = true` and emits `notifications/tools/list_changed`.
- Stale clients that call disabled tools receive a normal JSON policy denial with `isError=false`.
- Disabled-tool attempts are logged in History but do not increment Dashboard counters.

## Tool identity and names

- Core tool IDs are `core.<toolName>`.
- Provider tool IDs are `ext.<providerId>.<toolName>`.
- Provider tool rename is treated as a new tool because the stable ID changes.
- MCP-visible tool names must be globally unique.
- Core visible names stay exactly as today.
- Disabled and unavailable known tools still reserve MCP-visible names.
- Revoked providers' old tool names still reserve names unless an advanced hidden cleanup removes the provider record.
- Core tool names are never releasable.
- Collisions reject only the colliding tool, not the whole provider.

## Provider registration and approval

- Provider SDK uses WebSocket JSON-RPC 2.0 over localhost.
- Provider bridge port is MCP port + fixed offset.
- If bridge port is taken, provider bridge startup fails; core MCP server still runs.
- Bridge failure is shown in Dashboard and logged to Burp logger.
- Provider bridge is active only while MCP server is enabled/running.
- Provider registration requires manual approval.
- Pending providers may register tool descriptors before approval.
- Pending providers are persisted globally even if disconnected.
- Pending providers do not reserve tool names.
- On approval, MCP extension sends a bearer token over the existing pending WebSocket connection.
- SDK stores the token using the provider extension's Montoya `preferences()`.
- Revoking a provider invalidates token and requires approval again.
- Revoking preserves remembered per-tool enabled states.
- Valid-token reconnect accepts changed display name/version/tool list automatically.

## Provider SDK

- SDK ships as separate Gradle module in the same repo.
- SDK depends on Montoya API, likely `compileOnly`.
- SDK public API is Java-first; Kotlin convenience extensions may come later.
- SDK requires `MontoyaApi` at registration.
- SDK v1 exposes minimal provider/tool registration.
- Schemas, arguments, and return values use Jackson `JsonNode`.
- Provider handler returns a JSON object only.
- SDK validates returned `JsonNode` is an object.
- MCP extension validates input arguments against registered input schema before invoking provider handler.
- Provider tool calls have configurable timeout, default 60 seconds.
- Timeout applies to provider tools only in v1.
- Provider tools return final JSON only; no streaming/progress in v1.
- Calls are serialized per provider; calls to different providers can run concurrently.
- Core calls are not serialized with provider calls.
- SDK does not auto-retry in v1 if bridge is unavailable. It logs and fails silently from user perspective.
- SDK `register(...)` is idempotent for the same provider ID.

## Tool outputs

- All core and provider tools return JSON text content.
- The agent sees only the unwrapped data object, never the internal `{ result, data }` envelope.
- On technical failures, the agent sees the unwrapped error object and MCP `isError=true`.
- Policy denials use `isError=false` and a JSON object explaining the denial.
- Failed calls in analytics mean technical failures only.
- Denied calls appear as success in History.
- Core tool descriptions include concise output shape only, no examples.
- Repo docs define unwrapped output object shapes for all core tools.

## History

- History is an audit-style log optimized for “what did the agent do?”
- One History row per MCP `tools/call`.
- History always stores full raw input and full agent-visible output.
- History is contained in the Burp project.
- History storage uses Burp extension persistence (`extensionData()`), not external files.
- History write happens after tool execution.
- If History logging fails, tool result still returns; log failure to Burp error output only.
- History is not guaranteed complete and docs must not claim compliance-grade audit guarantees.
- History detail is beautified JSON only.
- History table is metadata-only.
- History filtering v1 is a grouped-by-provider multi-select checklist of tools.
- Filter defaults to all tools selected and is session-only.
- Column visibility preferences are global.

## History storage

- Project history uses compressed chunks in `extensionData()`.
- Compression is gzip in v1.
- Chunk size is 100 rows per chunk and is not configurable.
- Metadata index is stored separately in project `extensionData()` and is uncompressed.
- Metadata index is rebuildable from chunks.
- History row IDs are project-scoped monotonic numeric IDs.
- Row ID does not reset on Flush history.
- Row ID counter is separate from analytics counters.
- Flush history removes chunks and metadata index immediately.
- Flush requires confirmation and states lifetime analytics are not reset.
- 1 GiB storage warning popup fires at each additional GiB threshold.
- Popup is OK-only.
- Warning threshold uses binary GiB; popup text says GiB.
- Dashboard stored size display uses decimal MB/GB.

## Pagination

- Standardized pagination applies to all current core paginated tools:
  - scanner issues
  - proxy HTTP history
  - proxy HTTP history regex
  - organizer items
  - organizer items regex
  - proxy WebSocket history
  - proxy WebSocket history regex
- Response includes `items`, `count`, `offset`, `returned`, `total`, `hasMore`.
- `total` is always included.
- `hasMore = offset + returned < total`.
- `offset >= total` returns an empty page, not an error.
- Invalid pagination arguments are technical failures.
- Invalid regex is a technical failure.
- Core paginated tools use configurable max page size, default 20.
- Counts above max are clamped with structured warnings.
- `count` in response is effective clamped count.
- No `requestedCount` field.
- Warnings are an array named `warnings`, omitted when empty.
- Max page size applies to core tools only in v1.

## Documentation

- Repo docs use README overview with pointers to `docs/` directory files.
- In-app Docs tab is static bundled text with basic user setup and clickable fork repo link.
- Pagination contract is documented in repo docs only.
- No dedicated migration note for breaking output changes.

## Deferred Bambdas

- Bambda feature is parked for later.
- Public Montoya API supports importing a Bambda string only.
- Public Montoya API does not support list/read/delete/execute arbitrary saved Bambdas.
- Public Montoya API does not support CRUD of saved match-and-replace rules.
