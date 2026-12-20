package io.mcpgitlab.controller;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkiverse.mcp.server.ToolInputGuardrail;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import jakarta.enterprise.context.ApplicationScoped;

/** Checks the raw argument before JSON array conversion. */
@ApplicationScoped
public class IssueAttachmentInputGuardrail implements ToolInputGuardrail {

    /** Rejects scalar and object values in place of an attachment list. */
    @Override
    public void apply(ToolInputContext context) {
        Object value = context.getArguments().getValue("attachments");
        if (value == null) {
            return;
        }
        if (!(value instanceof JsonArray files)) {
            throw new ToolCallException("Invalid argument [attachments] - expected array");
        }
        for (Object file : files) {
            if (!(file instanceof JsonObject)) {
                throw new ToolCallException("Invalid argument [attachments] - expected file objects");
            }
        }
    }
}
