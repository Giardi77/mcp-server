# Bambdas Deferred PRD

## Status

Bambda feature is deferred. Do not implement as part of the first provider/history/dashboard work.

## Desired original scope

The desired user-facing feature was:

- Agents can write Bambdas.
- Agents can list Bambdas.
- Agents can read Bambdas.
- Agents can use Bambdas to filter Burp proxy history.
- Agents can create new match-and-replace rules.

## Research findings

Montoya API research for 2026.4 found:

Supported:

- `MontoyaApi.bambda()` exists.
- `Bambda.importBambda(String)` exists.
- Importing a script with the same ID replaces the existing library entry.
- Import returns status/errors.

Not supported by public API:

- List existing Bambdas.
- Read/export Bambda source.
- Delete Bambdas.
- Execute saved Bambda by ID/name.
- Create/list/update/delete saved Proxy Match and Replace rules.

Related but different support:

- `api.proxy().history(ProxyHistoryFilter)` can filter proxy history using extension-supplied Java/Kotlin logic.
- Extensions can modify proxy traffic via handlers, but that is not the same as creating Burp's saved Match and Replace rules.

## Implication

The original scope cannot be implemented faithfully with supported public Montoya APIs today.

Do not claim support for listing/reading/executing arbitrary user-created Burp Bambdas unless a future Montoya API exposes it.

## Future options

### Option A — Import/write only

Agent generates `.bambda` content and calls `importBambda`.

Pros:

- Directly supported.

Cons:

- Cannot list/read/delete/execute from MCP.

### Option B — MCP-owned Bambda registry

Store MCP-created Bambda source in MCP project/global storage and import it into Burp library.

Pros:

- MCP can list/read/update what it created.

Cons:

- Cannot see arbitrary user-created Bambdas.

### Option C — MCP-owned executable filters

Agent writes a constrained filter stored by MCP. MCP applies it to proxy history through extension-controlled filter logic.

Pros:

- Achieves reusable agent-authored history filtering.

Cons:

- Not real Burp saved Bambdas.
- Needs security review.

### Option D — Import + MCP-owned executable filters

Use real Bambda import for Burp UI and separate MCP-owned executable filters for MCP history queries.

Pros:

- Best user value under current APIs.

Cons:

- More complex and requires clear terminology.

## Security notes for future design

Bambdas/match-and-replace are high-risk because agents would author executable logic or traffic mutation rules.

Future design must decide:

- disabled-by-default vs opt-in group,
- review-before-import,
- execute permission vs write-only,
- whether generated code is stored in project history,
- whether code can access Montoya APIs or only a constrained DSL,
- how to prevent slow/resource-heavy scripts from harming Burp.
