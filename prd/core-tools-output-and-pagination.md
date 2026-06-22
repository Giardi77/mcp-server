# Core Tools Output and Pagination PRD

## Universal agent-visible output rule

All tools return MCP text content containing a JSON object string.

The agent sees only the unwrapped `data` object. It never sees the internal envelope.

Success example agent-visible output:

```json
{
  "encoded": "hello%20world"
}
```

Technical failure agent-visible output:

```json
{
  "error": "Invalid regex",
  "code": "invalid_regex"
}
```

MCP `isError=true` only for technical failures.

Policy denial example, `isError=false`:

```json
{
  "allowed": false,
  "code": "permission_denied",
  "reason": "HTTP request denied by Burp Suite"
}
```

## Technical failures

Use `isError=true` for:

- thrown exceptions,
- invalid regex,
- invalid pagination args,
- schema/serialization failure,
- provider timeout/bridge failure,
- Burp API technical failure.

Do not use `isError=true` for policy/user denials.

## Core output shape direction

Repo docs must define unwrapped output object shapes for all core tools. MCP tool descriptions should include concise output shape only, no examples.

Suggested output shapes below are implementation targets. Adjust field names only if implementation discovers a better fit; update docs consistently.

## Utility tools

### `url_encode`

Input: `content`.

Output:

```json
{
  "encoded": "..."
}
```

### `url_decode`

Output:

```json
{
  "decoded": "..."
}
```

### `base64_encode`

Output:

```json
{
  "encoded": "..."
}
```

### `base64_decode`

Output:

```json
{
  "decoded": "..."
}
```

### `generate_random_string`

Output:

```json
{
  "value": "..."
}
```

## HTTP tools

### `send_http1_request`

On success:

```json
{
  "response": "raw response string"
}
```

On no response:

```json
{
  "response": null
}
```

On policy denial, `isError=false`:

```json
{
  "allowed": false,
  "code": "permission_denied",
  "reason": "Send HTTP request denied by Burp Suite"
}
```

History input stores raw content before CRLF normalization.

### `send_http2_request`

Same output shape as HTTP/1.1:

```json
{
  "response": "raw response string"
}
```

or denial object.

### `create_repeater_tab`

Output:

```json
{
  "created": true
}
```

### `create_repeater_tab_http2`

Output:

```json
{
  "created": true
}
```

### `send_to_intruder`

Output:

```json
{
  "sent": true
}
```

## Burp options/config tools

### `output_project_options`

Output:

```json
{
  "json": "..."
}
```

If credential filtering is enabled, `json` is the filtered agent-visible JSON.

### `output_user_options`

Output:

```json
{
  "json": "..."
}
```

### `set_project_options`

If config editing enabled:

```json
{
  "applied": true
}
```

If disabled, `isError=false`:

```json
{
  "allowed": false,
  "code": "config_editing_disabled",
  "reason": "User has disabled configuration editing."
}
```

### `set_user_options`

Same shape as project options:

```json
{
  "applied": true
}
```

or config-editing-disabled denial.

## Professional-only / collaborator tools

### `get_scanner_issues`

Paginated response shape; see pagination section.

`items` contain serialized scanner issue objects.

### `generate_collaborator_payload`

Output:

```json
{
  "payload": "...",
  "payloadId": "...",
  "server": "..."
}
```

### `get_collaborator_interactions`

Output:

```json
{
  "interactions": [ ]
}
```

If none:

```json
{
  "interactions": []
}
```

## History and Organizer tools

These use standardized pagination.

### `get_proxy_http_history`

Items contain serialized proxy HTTP history entries.

### `get_proxy_http_history_regex`

Same page shape. Invalid regex is technical failure.

### `get_organizer_items`

Items contain serialized Organizer entries.

### `get_organizer_items_regex`

Same page shape. Invalid regex is technical failure.

### `get_proxy_websocket_history`

Items contain serialized WebSocket history entries.

### `get_proxy_websocket_history_regex`

Same page shape. Invalid regex is technical failure.

Policy denial for history access, `isError=false`:

```json
{
  "allowed": false,
  "code": "data_access_denied",
  "reason": "HTTP history access denied by Burp Suite"
}
```

Use relevant resource name in reason.

## Burp state/editor tools

### `set_task_execution_engine_state`

Output:

```json
{
  "running": true
}
```

or

```json
{
  "running": false
}
```

### `set_proxy_intercept_state`

Output:

```json
{
  "intercepting": true
}
```

or

```json
{
  "intercepting": false
}
```

### `get_active_editor_contents`

If active editor exists:

```json
{
  "available": true,
  "text": "..."
}
```

If none:

```json
{
  "available": false,
  "text": null
}
```

### `set_active_editor_contents`

If set:

```json
{
  "updated": true
}
```

If no active editor, `isError=false`:

```json
{
  "updated": false,
  "code": "no_active_editor",
  "reason": "No active editor"
}
```

If editor is not editable:

```json
{
  "updated": false,
  "code": "editor_not_editable",
  "reason": "Current editor is not editable"
}
```

## Pagination contract

Applies to all current core paginated tools.

Response shape:

```json
{
  "items": [],
  "count": 20,
  "offset": 0,
  "returned": 20,
  "total": 123,
  "hasMore": true
}
```

When clamped:

```json
{
  "items": [],
  "count": 20,
  "offset": 0,
  "returned": 20,
  "total": 123,
  "hasMore": true,
  "warnings": [
    {
      "code": "max_page_size_exceeded",
      "message": "Requested count exceeded maxPageSize"
    }
  ]
}
```

Rules:

- `total` always included.
- `count` is effective count after clamp.
- No `requestedCount`.
- Omit `warnings` when empty.
- `hasMore = offset + returned < total`.
- `offset >= total` returns empty page with `returned: 0` and `hasMore: false`.
- Negative offset is technical failure.
- Zero/negative count is technical failure.
- Invalid regex is technical failure.
- Configurable max page size default is 20.
- Max page size applies only to core paginated tools in v1.
