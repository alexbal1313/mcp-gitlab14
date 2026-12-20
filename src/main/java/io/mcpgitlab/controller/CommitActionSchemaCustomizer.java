package io.mcpgitlab.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.github.victools.jsonschema.generator.SchemaGeneratorConfigBuilder;
import io.mcpgitlab.dto.CommitAction;
import io.mcpgitlab.dto.IssueAttachment;
import io.quarkiverse.mcp.server.runtime.SchemaGeneratorConfigCustomizer;
import jakarta.enterprise.context.ApplicationScoped;

/** Preserves required commit action and attachment fields without the optional Jackson schema module. */
@ApplicationScoped
public class CommitActionSchemaCustomizer implements SchemaGeneratorConfigCustomizer {

    /**
     * Applies existing Jackson required annotations to commit action and attachment fields.
     *
     * @param builder schema generator configuration
     */
    @Override
    public void customize(SchemaGeneratorConfigBuilder builder) {
        builder.forFields().withRequiredCheck(field -> {
            Class<?> type = field.getDeclaringType().getErasedType();
            if (type != CommitAction.class && type != IssueAttachment.class) {
                return false;
            }
            JsonProperty property = field.getAnnotation(JsonProperty.class);
            return property != null && property.required();
        });
    }
}
