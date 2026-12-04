package io.mcpgitlab.controller;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Set;

/** Validates raw commit arguments before JSON type coercion. */
@ApplicationScoped
public class CommitInputGuardrail implements ToolInputGuardrail {

    private static final Set<String> STRING_FIELDS =
            Set.of("projectFullPath", "branch", "commitMessage", "authorName", "authorEmail");

    /**
     * Checks raw arguments before MCP type coercion.
     *
     * @param context raw tool call arguments
     */
    @Override
    public void apply(ToolInputContext context) {
        JsonObject arguments = context.getArguments();
        for (String field : arguments.fieldNames()) {
            Object value = arguments.getValue(field);
            if ("actions".equals(field)) {
                if (value != null && !(value instanceof JsonArray)) {
                    throw new ToolCallException("Invalid argument [actions] - expected array");
                }
            } else if (!STRING_FIELDS.contains(field)) {
                throw new ToolCallException("Invalid argument - unsupported field");
            } else if (value != null && !(value instanceof String)) {
                throw new ToolCallException("Invalid argument [%s] - expected string".formatted(field));
            }
        }
    }
}
