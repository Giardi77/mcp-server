# Implementation Plan

This plan is for handoff to implementation agents. Keep modules deep: callers should use small interfaces, with persistence/bridge/UI details hidden behind implementation modules.

## PRD reference index

Before implementation, read the component PRDs that match the phase you are taking. The phase summaries below are intentionally short; the linked PRDs contain the detailed decisions and edge cases.

- [PRD overview](README.md)
- [Glossary](glossary.md)
- [Decision log](decisions.md)
- [UI PRD](ui.md)
- [Tool registry PRD](tool-registry.md)
- [Provider bridge PRD](provider-bridge.md)
- [Provider SDK PRD](provider-sdk.md)
- [History and analytics PRD](history-and-analytics.md)
- [Storage PRD](storage.md)
- [Core tools output and pagination PRD](core-tools-output-and-pagination.md)
- [Security and trust PRD](security.md)
- [Documentation PRD](docs.md)
- [Deferred Bambdas PRD](bambdas-deferred.md)

If a phase summary conflicts with a component PRD, follow [Decision log](decisions.md) and the relevant component PRD.

## Phase 0 — Fork and branch setup

Primary references:

- [PRD overview](README.md)
- [Decision log](decisions.md)

Status at PRD creation:

- GitHub fork created at <https://github.com/Giardi77/mcp-server>.
- Local remote `fork` points to `https://github.com/Giardi77/mcp-server.git`.
- Local remote `origin` still points to `https://github.com/PortSwigger/mcp-server.git` only as an upstream source.

Fork policy:

- This is a standalone fork, not a change intended for PortSwigger upstream.
- Do not open pull requests back to PortSwigger.
- Push implementation work to the `fork` remote.

Remaining implementation setup:

1. Create an implementation branch from the desired fork/upstream baseline.
2. Push implementation work to the `fork` remote.

Acceptance:

- Implementation branch points at the fork remote.

## Phase 1 — Core domain modules

Primary references:

- [Glossary](glossary.md)
- [Decision log](decisions.md)
- [Tool registry PRD](tool-registry.md)
- [Storage PRD](storage.md)
- [History and analytics PRD](history-and-analytics.md)

Create internal modules before changing UI heavily.

Suggested modules:

- `ToolRegistry`
- `ToolDescriptor`
- `ToolProvider`
- `ToolCallRouter`
- `ToolExecutionRecorder`
- `GlobalToolStateStore`
- `ProjectHistoryStore`
- `ProjectAnalyticsStore`

Responsibilities:

- Register core tool descriptors and handlers through the registry.
- Support live provider tool descriptors and provider states.
- Enforce global MCP-visible name uniqueness.
- Filter `tools/list` to live + approved + enabled tools.
- Route stale/disabled/provider-unavailable calls correctly.
- Emit tool-list changed notifications.
- Wrap executions with output conversion, history logging, and analytics updates.

Acceptance:

- Existing core tools can be represented as descriptors with stable IDs.
- Disabled tools are not listed.
- Disabled tool calls return JSON policy denial with `isError=false`.
- Provider unavailable/unapproved calls return technical error where specified.
- `tools.listChanged = true` is declared.

## Phase 2 — Core output contract and pagination

Primary references:

- [Core tools output and pagination PRD](core-tools-output-and-pagination.md)
- [Tool registry PRD](tool-registry.md)
- [Security and trust PRD](security.md)

Refactor core tools to return JSON objects as agent-visible text content.

Rules:

- Agent sees only the unwrapped data object.
- Technical failures set MCP `isError=true` and return JSON error object.
- Policy denials set `isError=false` and return JSON denial object.
- Core tool descriptions include concise output shape only.
- All current paginated core tools use standardized pagination.

Acceptance:

- Every current core tool returns valid JSON object text.
- Pagination output includes `items`, `count`, `offset`, `returned`, `total`, `hasMore`.
- Invalid regex and invalid pagination arguments become technical failures.
- `count` above max is clamped with structured warning.

## Phase 3 — Project history and analytics storage

Primary references:

- [History and analytics PRD](history-and-analytics.md)
- [Storage PRD](storage.md)
- [Security and trust PRD](security.md)

Implement project-contained History and lifetime analytics.

Storage:

- History chunks: gzip-compressed JSON, 100 rows per chunk.
- Metadata index: uncompressed JSON in project `extensionData()`.
- Analytics: project `extensionData()` separate from History rows.
- Row IDs: monotonic numeric, do not reset on flush.

Execution behavior:

1. Execute tool.
2. Build agent-visible output JSON object.
3. Update lifetime counters after execution for enabled tool executions.
4. Append History row after execution.
5. If History append fails, log to Burp error output only; still return tool result.

Acceptance:

- One row is written per `tools/call` for normal, technical failure, and disabled attempts.
- Disabled attempts do not increment analytics.
- Flush removes chunks and metadata index but not analytics or next row ID.
- 1 GiB popup fires at each additional GiB threshold.

## Phase 4 — Dashboard UI

Primary references:

- [UI PRD](ui.md)
- [Tool registry PRD](tool-registry.md)
- [Provider bridge PRD](provider-bridge.md)
- [History and analytics PRD](history-and-analytics.md)
- [Storage PRD](storage.md)

Replace the existing single settings surface with a tabbed MCP suite tab.

Dashboard contains:

- Existing server settings and toggles.
- `maxPageSize` setting, default 20.
- Provider tool timeout setting, default 60 seconds.
- Tool table grouped by provider/extension.
- Enable/disable controls for every known tool, including unavailable provider tools.
- Provider approval, revoke, and advanced hidden cleanup controls.
- Bridge unavailable warning if provider bridge fails to bind.
- Analytics: total calls, technical failures, top 3 most-called tools, history row count, approximate stored size.

Acceptance:

- Tool enable/disable works while server stopped and while running.
- While running, enable/disable updates `tools/list` immediately and emits notification.
- Provider states visible: pending, approved/live, approved/unavailable, revoked, rejected-tool rows.

## Phase 5 — History UI

Primary references:

- [UI PRD](ui.md)
- [History and analytics PRD](history-and-analytics.md)
- [Storage PRD](storage.md)

History tab layout:

- Top toolbar with grouped tool filter popover and destructive Flush history button.
- Horizontal split: table/list left, beautified JSON detail right.
- Selecting a row updates detail immediately.
- Infinite scroll list, newest first.
- Metadata-only table columns:
  - Timestamp
  - Tool name
  - Provider
  - Status
  - Duration
  - Input size
  - Output size
- Column visibility preferences are global.
- Tool filter is a grouped-by-provider multi-select checklist, all selected by default, session-only.

Acceptance:

- Infinite scroll loads rows newest first.
- Tool filter works by stable tool ID but displays current label.
- Detail shows one beautified event object.
- Flush confirmation states lifetime analytics are not reset.

## Phase 6 — Provider bridge

Primary references:

- [Provider bridge PRD](provider-bridge.md)
- [Provider SDK PRD](provider-sdk.md)
- [Tool registry PRD](tool-registry.md)
- [Security and trust PRD](security.md)
- [Storage PRD](storage.md)

Implement provider bridge as localhost WebSocket JSON-RPC 2.0.

Lifecycle:

- Bridge active only when MCP server is running.
- Port = MCP server port + fixed offset.
- Bridge bind failure does not stop core MCP server.
- Bridge bind failure logs to Burp logger and appears in Dashboard.

JSON-RPC methods:

- `provider/register`
- `tool/register`
- `tool/unregister`
- `tool/call` from MCP extension to SDK
- provider status/approval notifications

Acceptance:

- Unapproved provider gets pending response and connection stays open.
- Approval sends bearer token over existing connection.
- Reconnect with valid token is accepted automatically.
- Invalid token/revoked provider rejected and logged.
- Calls serialized per provider and concurrent across providers.
- Provider timeout enforced with configurable default 60 seconds.

## Phase 7 — Provider SDK module

Primary references:

- [Provider SDK PRD](provider-sdk.md)
- [Provider bridge PRD](provider-bridge.md)
- [Security and trust PRD](security.md)

Add a separate Gradle module for provider SDK.

SDK decisions:

- Java-first API.
- Kotlin helpers later, not v1 requirement.
- Requires `MontoyaApi`.
- Uses Jackson `JsonNode` for schema, arguments, and data result.
- Minimal API: register provider, register tool.
- Stores bearer token in provider extension `api.persistence().preferences()`.
- Registers unload handler for cleanup/disconnect.
- One-shot connection attempt in v1; no automatic retry.
- `register(...)` idempotent for the same provider ID.
- Validates handler result is JSON object.

Acceptance:

- A sample provider extension can register provider + tool with a few lines of Java.
- If MCP bridge unavailable, SDK logs and otherwise fails silently.
- If pending, provider can stay connected until approval.

## Phase 8 — Docs

Primary references:

- [Documentation PRD](docs.md)
- [Core tools output and pagination PRD](core-tools-output-and-pagination.md)
- [Provider SDK PRD](provider-sdk.md)
- [History and analytics PRD](history-and-analytics.md)
- [Security and trust PRD](security.md)
- [Deferred Bambdas PRD](bambdas-deferred.md)

Repo docs:

- Expand README as overview and link to detailed docs.
- Add `docs/` directory with at least:
  - user setup
  - tool output contract
  - pagination
  - provider SDK
  - history and analytics
  - security/trust model

In-app Docs tab:

- Static bundled basic setup text.
- Clickable external link to fork repo.

Acceptance:

- All core output object shapes documented in repo docs.
- Provider SDK quickstart documented in repo docs.
- In-app Docs tab works offline.

## Phase 9 — Verification strategy

Primary references:

- [Implementation decisions](decisions.md)
- [Tool registry PRD](tool-registry.md)
- [Core tools output and pagination PRD](core-tools-output-and-pagination.md)
- [History and analytics PRD](history-and-analytics.md)
- [Storage PRD](storage.md)
- [Provider bridge PRD](provider-bridge.md)
- [Provider SDK PRD](provider-sdk.md)
- [UI PRD](ui.md)

Tests should target module interfaces, not UI plumbing where possible.

Required coverage areas:

- Registry filtering and collisions.
- Enable/disable immediate behavior and list changed notifications.
- Core output JSON conversion.
- Pagination validation/clamping/total/empty pages.
- History chunk append/read/flush/index rebuild.
- Analytics persistence and non-reset on flush.
- Provider bridge approval/token/revoke flows.
- Provider SDK handler result validation and error mapping.
- Dashboard/History UI smoke tests where feasible.

Do not use mocks for behavior that can be exercised through real module interfaces; use fakes/adapters at seams.
