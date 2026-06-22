# Documentation PRD

## Repo documentation

Use README as overview and `docs/` directory for detailed docs.

README should cover:

- What the fork adds.
- Basic installation/build usage.
- Link to in-depth docs.
- Warning that tool output format is JSON objects if useful, but no dedicated migration note.

Suggested `docs/` files:

- `docs/user-setup.md`
- `docs/tool-output-contract.md`
- `docs/pagination.md`
- `docs/provider-sdk.md`
- `docs/history-and-analytics.md`
- `docs/security.md`

Repo docs must include:

- Core tool output object shapes for all core tools.
- Pagination contract.
- Provider SDK quickstart.
- Provider bridge trust/auth limitations.
- History full-storage warning.
- Dashboard/History basics.

## In-app Docs tab

Docs tab is static bundled text.

Contents:

- Basic user setup only.
- How to enable MCP server.
- How to configure MCP client at configured host/port.
- Mention Dashboard and History at a high level.
- Clickable external link to fork repo.

Do not include in v1:

- Live fetched docs.
- Full provider SDK docs.
- Full pagination contract.
- Full tool reference.

## Link behavior

Fork repo link is clickable and opens externally using existing `Anchor` pattern.

## Tool descriptions

Core MCP tool descriptions include concise output shape only. No examples in descriptions.

Repo docs can be more detailed, but should stay consistent with descriptions.

## Migration note

Decision: no dedicated migration note for breaking output changes.

If implementation agents choose to mention changed output format in README, keep it as part of general feature overview, not a migration section.
