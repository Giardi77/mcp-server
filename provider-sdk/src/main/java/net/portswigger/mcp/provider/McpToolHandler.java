package net.portswigger.mcp.provider;

import com.fasterxml.jackson.databind.JsonNode;

@FunctionalInterface
public interface McpToolHandler {
    JsonNode handle(JsonNode arguments) throws Exception;
}
