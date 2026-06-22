package net.portswigger.mcp.provider;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.Registration;
import burp.api.montoya.extension.Extension;
import burp.api.montoya.logging.Logging;
import burp.api.montoya.persistence.Persistence;
import burp.api.montoya.persistence.Preferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;

class McpProviderValidationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void invalidProviderIdsAreRejectedLocally() {
        assertThrows(IllegalArgumentException.class, () -> McpProvider.register(api(), "Bad Provider", "Bad", "1.0.0"));
    }

    @Test
    void invalidToolDescriptorsAreRejectedLocally() {
        McpProvider provider = McpProvider.register(
            api(),
            "com.example.validation",
            "Validation",
            "1.0.0",
            BridgeOptions.forUri(URI.create("ws://127.0.0.1:1/provider")).withConnectTimeout(Duration.ofMillis(10))
        );
        ObjectNode schema = MAPPER.createObjectNode();
        schema.put("type", "object");

        assertThrows(IllegalArgumentException.class, () -> provider.tool("bad name", "bad", schema, arguments -> schema));
        assertThrows(IllegalArgumentException.class, () -> provider.tool("valid_name", "bad", MAPPER.createArrayNode(), arguments -> schema));
        provider.close();
    }

    private static MontoyaApi api() {
        Preferences preferences = proxy(Preferences.class);
        Persistence persistence = proxy(Persistence.class, (proxy, method, args) -> {
            if (method.getName().equals("preferences")) return preferences;
            return defaultValue(method.getReturnType());
        });
        Registration registration = proxy(Registration.class);
        Extension extension = proxy(Extension.class, (proxy, method, args) -> {
            if (method.getName().equals("registerUnloadingHandler")) return registration;
            return defaultValue(method.getReturnType());
        });
        Logging logging = proxy(Logging.class);
        return proxy(MontoyaApi.class, (proxy, method, args) -> switch (method.getName()) {
            case "persistence" -> persistence;
            case "extension" -> extension;
            case "logging" -> logging;
            default -> defaultValue(method.getReturnType());
        });
    }

    private static <T> T proxy(Class<T> type) {
        return proxy(type, (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}
