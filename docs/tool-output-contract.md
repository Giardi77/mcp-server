# Tool output contract

All MCP tools return text content containing a JSON object. The agent sees the unwrapped data object only.

Technical failures set MCP `isError=true` and return:

```json
{"error":"...","code":"..."}
```

Policy denials set `isError=false`, for example:

```json
{"allowed":false,"code":"tool_disabled","reason":"Tool disabled by user"}
```

## Core tool output shapes

- `url_encode`: `{ "encoded": string }`
- `url_decode`: `{ "decoded": string }`
- `base64_encode`: `{ "encoded": string }`
- `base64_decode`: `{ "decoded": string }`
- `generate_random_string`: `{ "value": string }`
- `send_http1_request`: `{ "response": string|null }` or denial object
- `send_http2_request`: `{ "response": string|null }` or denial object
- `create_repeater_tab`: `{ "created": true }`
- `create_repeater_tab_http2`: `{ "created": true }`
- `send_to_intruder`: `{ "sent": true }`
- `output_project_options`: `{ "json": string }`
- `output_user_options`: `{ "json": string }`
- `set_project_options`: `{ "applied": true }` or config-editing denial
- `set_user_options`: `{ "applied": true }` or config-editing denial
- `get_scanner_issues`: paginated object
- `generate_collaborator_payload`: `{ "payload": string, "payloadId": string, "server": string }`
- `get_collaborator_interactions`: `{ "interactions": array }`
- `get_proxy_http_history`: paginated object or data-access denial
- `get_proxy_http_history_regex`: paginated object or data-access denial; invalid regex is a technical failure
- `get_organizer_items`: paginated object or data-access denial
- `get_organizer_items_regex`: paginated object or data-access denial; invalid regex is a technical failure
- `get_proxy_websocket_history`: paginated object or data-access denial
- `get_proxy_websocket_history_regex`: paginated object or data-access denial; invalid regex is a technical failure
- `set_task_execution_engine_state`: `{ "running": boolean }`
- `set_proxy_intercept_state`: `{ "intercepting": boolean }`
- `get_active_editor_contents`: `{ "available": boolean, "text": string|null }`
- `set_active_editor_contents`: `{ "updated": boolean, "code"?: string, "reason"?: string }`

See [pagination](pagination.md) for page details.
