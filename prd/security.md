# Security and Trust PRD

## Trust model

- Burp user is the primary trusted actor.
- MCP clients/agents are untrusted automation.
- Installed Burp extensions are powerful and trusted enough to request provider registration, but MCP exposure still requires manual user approval.
- Localhost provider bridge cannot prove a connection is a Burp extension.
- Provider bridge should be described honestly as local provider bridge, optimized for Burp extension SDK usage.

## MCP clients

Untrusted MCP clients can:

- discover advertised enabled tools,
- call advertised enabled tools,
- call stale disabled/unavailable names if previously known.

Server must:

- hide disabled tools from `tools/list`,
- emit list-changed notifications on changes,
- return clear JSON denial/error objects for stale calls,
- log full agent inputs/outputs in project history when possible.

## Provider approval

Manual approval is the trust checkpoint for provider registration.

Pending provider UI must show:

- provider ID,
- display name,
- version,
- tool list,
- tool schemas on demand.

Approval creates a bearer token.

Revocation invalidates token.

Advanced cleanup can remove provider record and release reserved names.

## Bearer token limitations

v1 uses plain bearer token.

Risks:

- If token is stolen, provider can be impersonated.
- Montoya preferences are not documented as encrypted/secret storage.
- Same-user local processes may access local configuration depending OS and Burp internals.

Mitigations v1:

- Tokens are generated after manual user approval.
- Tokens are stored in provider extension preferences and MCP extension preferences, not project files.
- Token identity is provider ID + token.
- Wrong token is rejected and logged.
- User can revoke provider.

Deferred stronger options:

- Provider keypair and challenge/response.
- OS credential store.
- mTLS.
- Session encryption.

Diffie-Hellman alone is not identity; it would only negotiate a session secret.

## Full history sensitivity

Decision: History stores full raw inputs and full agent-visible outputs in the Burp project.

Consequences:

- Project files may contain credentials, cookies, raw HTTP requests/responses, config JSON, collaborator payloads, third-party extension data.
- Sharing a Burp project shares this history.
- History has manual Flush.
- History warning popup appears at each additional GiB.
- Docs/UI must avoid claiming history is sanitized or compliance-grade.

History stores exactly what the agent sends/sees:

- Input before normalization.
- Output after credential filtering if the agent sees filtered output.
- No raw pre-filter output stored.

## Failures and denials

Technical failures:

- Set MCP `isError=true`.
- Increment technical failure analytics.
- History status `technical_failure`.

Policy denials:

- MCP `isError=false`.
- History status `success`.
- Return JSON object with `allowed:false` or action-specific fields.

Disabled tools:

- Not advertised.
- Stale disabled calls return policy denial, not technical error.
- Logged in History.
- Do not increment analytics.

Provider unapproved/revoked/unavailable stale calls:

- Technical error by decision.
- Logged as `technical_failure`.
- Increment technical failure analytics.

## Bambda security

Bambda feature is deferred.

Reason:

- Agent-authored Bambda code crosses into executable code / traffic mutation.
- Public Montoya API does not expose enough safe primitives for original desired feature set.
- Future design must revisit review/approval/execution boundaries.

## Non-goals v1

- No proof that provider connection came from a Burp extension.
- No encrypted token storage guarantee.
- No automatic redaction/truncation in History.
- No sandbox for provider tools.
- No Bambda execution feature.
