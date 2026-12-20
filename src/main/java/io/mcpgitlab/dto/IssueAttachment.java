package io.mcpgitlab.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

/** A client-supplied file with a name and standard base64 content. */
public record IssueAttachment(
        @JsonProperty(value = "fileName", required = true) String fileName,
        @JsonProperty(value = "contentBase64", required = true) String contentBase64) {

    private static final Set<String> FIELDS = Set.of("fileName", "contentBase64");

    /** Rejects unexpected fields and prevents implicit conversion to strings. */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static IssueAttachment fromJson(JsonNode source) {
        if (!source.isObject()) {
            throw new IllegalArgumentException("Expected an attachment object");
        }
        for (var field : source.properties()) {
            if (!FIELDS.contains(field.getKey())) {
                throw new IllegalArgumentException("Unknown attachment field");
            }
        }
        return new IssueAttachment(readString(source, "fileName"), readString(source, "contentBase64"));
    }

    private static String readString(JsonNode source, String field) {
        JsonNode value = source.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return value.textValue();
    }

    /** Omits file contents from diagnostics. */
    @Override
    public String toString() {
        return "IssueAttachment[fileName=" + fileName + "]";
    }
}
