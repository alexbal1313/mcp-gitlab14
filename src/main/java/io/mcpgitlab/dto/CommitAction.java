package io.mcpgitlab.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

/**
 * One file action in a commit batch.
 *
 * @param action action kind
 * @param filePath target path relative to the repository root
 * @param previousPath source path for a move
 * @param content complete new content; an empty string is allowed
 * @param encoding encoding of explicitly supplied content
 * @param lastCommitId last known commit of the affected file
 */
public record CommitAction(
        @JsonProperty(value = "action", required = true) Kind action,
        @JsonProperty(value = "filePath", required = true) String filePath,
        String previousPath, String content, Encoding encoding, String lastCommitId) {

    private static final Set<String> FIELDS =
            Set.of("action", "filePath", "previousPath", "content", "encoding", "lastCommitId");

    /** Supported file actions. */
    public enum Kind {
        create, update, delete, move
    }

    /** Supported content encodings. */
    public enum Encoding {
        text, base64
    }

    /**
     * Reads an action from JSON, validating field names and string types.
     *
     * @param source JSON action object
     * @return typed file action
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static CommitAction fromJson(JsonNode source) {
        if (!source.isObject()) {
            throw new IllegalArgumentException("File action must be an object");
        }
        for (var field : source.properties()) {
            if (!FIELDS.contains(field.getKey())) {
                throw new IllegalArgumentException("Unknown file action field");
            }
        }
        String action = readString(source, "action");
        String encoding = readString(source, "encoding");
        return new CommitAction(action == null ? null : Kind.valueOf(action), readString(source, "filePath"),
                readString(source, "previousPath"), readString(source, "content"),
                encoding == null ? null : Encoding.valueOf(encoding), readString(source, "lastCommitId"));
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
}
