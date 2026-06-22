# Storage PRD

## Storage split

Use Montoya persistence with split responsibilities.

Global user-level state:

- MCP extension `api.persistence().preferences()`.
- Single versioned JSON blob.

Project-contained state:

- MCP extension `api.persistence().extensionData()`.
- History chunks.
- History metadata index.
- Lifetime project analytics.
- Row ID counter and warning thresholds.

## Global preferences blob

Store as one versioned JSON blob in MCP extension preferences.

Contains:

- approved provider IDs,
- revoked provider IDs,
- provider bearer tokens as known by MCP extension,
- remembered per-tool enabled/disabled state,
- last-seen provider metadata,
- last-seen provider tool metadata,
- rejected tool status/reason if useful for Dashboard,
- global column visibility preferences.

Example conceptual shape:

```json
{
  "schemaVersion": 1,
  "providers": {
    "com.example.provider": {
      "status": "approved",
      "displayName": "Example Provider",
      "version": "1.0.0",
      "token": "...",
      "tools": {
        "ext.com.example.provider.example_tool": {
          "name": "example_tool",
          "description": "...",
          "enabled": true,
          "lastSeenStatus": "unavailable"
        }
      }
    }
  },
  "coreTools": {
    "core.url_encode": { "enabled": true }
  },
  "ui": {
    "historyColumns": {
      "timestamp": true,
      "tool": true,
      "provider": true,
      "status": true,
      "duration": true,
      "inputSize": true,
      "outputSize": true
    }
  }
}
```

Implementation can choose exact shape, but must version it.

## Project history chunks

History rows are stored in gzip-compressed chunks in `extensionData()`.

- 100 rows per chunk.
- Chunk row count is internal and not configurable.
- Compression: gzip in v1.
- Full event objects live in chunks.

Suggested keys:

```text
history.chunk.<chunkNumber>
history.chunk.count
history.nextRowId
```

Exact key names are implementation details; keep behind `ProjectHistoryStore`.

## Metadata index

Separate uncompressed metadata index in project `extensionData()`.

Purpose:

- Infinite scroll table rendering without decompressing full payload chunks.
- Tool filtering.
- Row-to-chunk lookup.

Index is rebuildable from chunks.

Metadata entry should include:

- row ID,
- timestamp,
- tool ID,
- historical tool name,
- provider ID,
- historical provider display name,
- status,
- duration,
- input size,
- output size,
- chunk ID/number.

## Row IDs

- Project-scoped monotonic numeric IDs.
- Do not reset on Flush history.
- Separate from analytics counters.

## Flush behavior

Flush history:

- Deletes/removes compressed chunks.
- Deletes/removes metadata index.
- Does not reset row ID counter.
- Does not reset analytics.
- Requires confirmation.

If Montoya persistence lacks direct delete for a key, store empty/zeroed structures and ensure old chunks are no longer referenced. Prefer actual key removal if API supports it.

## Analytics storage

Stored separately in project `extensionData()`.

Contains lifetime project stats:

- total calls,
- technical failures,
- per-tool call counts,
- per-tool technical failure counts,
- maybe most-called cache if useful.

Analytics persist through History flush.

## Size accounting

1 GiB popup threshold uses total history footprint:

- compressed chunk bytes,
- plus metadata index bytes.

Threshold uses binary GiB:

```text
1 GiB = 1,073,741,824 bytes
```

Dashboard stored size display uses decimal MB/GB by decision, even though popup uses GiB.

## Persistence caveats

Research findings:

- `extensionData()` stores data in the Burp project file when a project exists, otherwise memory-only.
- `preferences()` uses Java preference store and survives extension reloads/Burp restarts.
- Montoya docs do not state that preferences are encrypted or a credential vault.
- Cross-extension reads are not part of documented Montoya API, but privacy is not a cryptographic guarantee.

Bearer tokens:

- Provider SDK stores token in provider extension preferences.
- MCP extension stores provider token in its own preferences.
- Do not store tokens in project history or project extension data.
