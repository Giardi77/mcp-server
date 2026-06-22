# Pagination

Core paginated tools return one JSON object:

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

Rules:

- `count` is the effective count after clamping.
- `total` is always included.
- `hasMore` is `offset + returned < total`.
- `offset >= total` returns an empty page with `returned: 0` and `hasMore: false`.
- Negative `offset` and zero/negative `count` are technical failures (`isError=true`).
- Invalid regex arguments are technical failures (`isError=true`).
- `maxPageSize` defaults to 20 and applies to core paginated tools only.
- If requested `count` exceeds `maxPageSize`, the response is clamped and includes:

```json
{
  "warnings": [
    {
      "code": "max_page_size_exceeded",
      "message": "Requested count exceeded maxPageSize"
    }
  ]
}
```

Paginated core tools:

- `get_scanner_issues`
- `get_proxy_http_history`
- `get_proxy_http_history_regex`
- `get_organizer_items`
- `get_organizer_items_regex`
- `get_proxy_websocket_history`
- `get_proxy_websocket_history_regex`
