# Security and trust model

- The Burp user is the primary trusted actor.
- MCP clients and agents are untrusted automation.
- Installed Burp extensions can request provider registration, but MCP exposure requires manual user approval.
- The localhost provider bridge cannot prove a connection came from a Burp extension.

## MCP clients

Disabled tools are hidden from `tools/list`. If a stale client calls a disabled known tool, the server returns a JSON policy denial with `isError=false`.

Provider tools whose provider is unapproved, revoked, or unavailable return JSON technical failures with `isError=true`.

## Provider tokens

Provider approval creates a plain bearer token. The MCP extension stores provider tokens in its own preferences. Provider SDK extensions store their token in their own Montoya preferences.

Limitations:

- Preferences are not documented as encrypted secret storage.
- Same-user local processes may be able to access local configuration depending on OS and Burp internals.
- A stolen token can impersonate the provider until revoked.

Revoking a provider invalidates the token and requires approval again.

## History sensitivity

History stores full raw inputs and full agent-visible outputs in the Burp project. It is not sanitized and is not a compliance-grade audit ledger. Sharing a Burp project shares this History unless it is flushed first.

## Deferred Bambdas

Bambda creation/list/read/execute and saved match-and-replace management are not implemented in v1 because public Montoya APIs do not expose the full required feature set.
