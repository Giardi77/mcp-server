# Provider SDK

The provider SDK lets another Burp extension expose MCP tools through this MCP extension. It is Java-first and uses Jackson `JsonNode` for schemas, arguments, and returned data.

## Gradle dependency

The SDK is in the `provider-sdk` Gradle module. It depends on Montoya API as `compileOnly`.

## Quickstart

```java
import burp.api.montoya.BurpExtension;
import burp.api.montoya.MontoyaApi;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import net.portswigger.mcp.provider.McpProvider;

public final class ExampleProvider implements BurpExtension {
    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName("Example MCP Provider");

        ObjectNode schema = mapper.createObjectNode();
        schema.put("type", "object");
        schema.putObject("properties").putObject("message").put("type", "string");

        McpProvider.register(api, "com.example.provider", "Example Provider", "1.0.0")
            .tool("example_echo", "Echoes a message", schema, arguments -> {
                ObjectNode result = mapper.createObjectNode();
                result.set("echo", arguments.path("message"));
                return result;
            });
    }
}
```

## Behavior

- `McpProvider.register(...)` makes one connection attempt.
- If the bridge is unavailable, the SDK logs and otherwise fails silently from the user perspective.
- Registration is idempotent for the same provider ID.
- Pending providers can remain connected until approved on the MCP Dashboard.
- Approval sends a bearer token over the existing connection; the SDK stores it in provider extension preferences.
- Provider handlers receive `JsonNode` arguments and must return an object `JsonNode`.
- Non-object returns and thrown exceptions become provider technical failures.
- The SDK registers an unload handler to close the bridge connection.

## Dynamic tools

`provider.tool(...)` sends a dynamic `tool/register` message if the bridge is connected. The bridge protocol also supports `tool/unregister` for future public handle support.

## Trust limitation

The bridge is localhost WebSocket JSON-RPC. It is optimized for Burp extension SDK usage but cannot cryptographically prove the peer is a Burp extension.
