package io.mcpgitlab.controller;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;

/** Validates raw argument types for closing and reopening issues. */
@ApplicationScoped
public class IssueStateInputGuardrail implements ToolInputGuardrail {

    /**
     * Checks raw arguments before MCP type coercion.
     *
     * @param context raw tool call arguments
     */
    @Override
    public void apply(ToolInputContext context) {
        JsonObject arguments = context.getArguments();
        Object projectFullPath = arguments.getValue("projectFullPath");
        if (projectFullPath != null && !(projectFullPath instanceof String)) {
            throw new ToolCallException("Invalid argument [projectFullPath] - expected string");
        }
        Object iid = arguments.getValue("iid");
        if (iid != null && !(iid instanceof Integer)
                && !(iid instanceof Long value && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE)) {
            throw new ToolCallException("Invalid argument [iid] - expected integer");
        }
    }
}
