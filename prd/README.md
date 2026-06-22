# MCP Server Fork PRD

This directory is the handoff package for implementing the planned fork of the Burp Suite MCP Server extension.

The source conversation was a grilling/design session. The decisions here are intentionally explicit so implementation agents do not need access to the chat transcript.

## Product goals

- Turn the single MCP settings page into a tabbed MCP suite tab.
- Add tool enable/disable management with immediate MCP tool-list updates.
- Add project-contained tool call history with full inputs and outputs.
- Add lifetime project analytics for MCP tool usage.
- Add a third-party provider SDK so other Burp extensions can expose MCP tools through this extension.
- Standardize core tool outputs as JSON objects and standardize pagination.
- Add repo documentation and a static in-app Docs tab.

## Current repo facts verified before planning

- Core tools are currently registered centrally in `Server.registerTools(...)`.
- Current MCP server capabilities declare `tools.listChanged = false`; dynamic enable/disable requires changing this to true and emitting `notifications/tools/list_changed`.
- Current history-like tools already use `count` and `offset` parameters, but return string output rather than a structured page object.
- Montoya research found no supported inter-extension service registry or object lookup; the provider SDK therefore uses a localhost WebSocket bridge hidden behind the SDK API.
- Montoya Bambda research found only `api.bambda().importBambda(String)` in the public API. Listing/reading/deleting/executing saved Bambdas and CRUD for saved match-and-replace rules are not exposed publicly. Bambda work is deferred.

## File map

- `glossary.md` — canonical terms for the planned fork.
- `decisions.md` — decision log grouped by area.
- `implementation-plan.md` — phased build plan and acceptance criteria.
- `ui.md` — Dashboard, History, Docs, approval, and management UI.
- `tool-registry.md` — registry, tool identity, enablement, collisions, notifications.
- `provider-bridge.md` — localhost WebSocket JSON-RPC bridge between MCP extension and provider SDK.
- `provider-sdk.md` — Java-first SDK public surface and behavior.
- `history-and-analytics.md` — audit history and lifetime analytics behavior.
- `storage.md` — global/project persistence, chunks, index, size warning, flush.
- `core-tools-output-and-pagination.md` — universal JSON output behavior and core pagination contract.
- `security.md` — trust model, sensitive history, provider auth limits, and deferred Bambda risks.
- `docs.md` — repo docs and in-app Docs tab plan.
- `bambdas-deferred.md` — Bambda feasibility research and future options.

## Fork logistics

GitHub fork created at <https://github.com/Giardi77/mcp-server>. The local repository has a `fork` remote pointing at that fork and keeps `origin` pointing at PortSwigger only as the upstream source. This fork is a standalone project: implementation work should be pushed to `fork`, and no pull request back to PortSwigger is planned or desired.
