package io.mcpgitlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.DynamicTest;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;

import java.net.URI;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@QuarkusTestResource(GitLabTestResource.class)
public class McpContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TestHTTPResource("/mcp")
    URI endpoint;
    GitLabStub gitlab;
    private McpTestClient client;

    @BeforeEach
    void initialize() throws Exception {
        if (client != null) client.close();
        client = new McpTestClient(endpoint);
        client.initialize();
    }

    @AfterEach
    void shutdown() throws Exception {
        if (client != null) client.close();
    }

    @TestFactory
    List<DynamicTest> everyToolMatchesItsGitLabContract() throws Exception {
        return scenarios("/contracts/tools.json");
    }

    @TestFactory
    List<DynamicTest> errorsAndBoundaryCases() throws Exception {
        return scenarios("/contracts/edge-cases.json");
    }

    private List<DynamicTest> scenarios(String resource) throws Exception {
        JsonNode scenarios;
        try (var input = getClass().getResourceAsStream(resource)) {
            scenarios = JSON.readTree(input);
        }
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode scenario : scenarios) {
            tests.add(DynamicTest.dynamicTest(scenario.get("name").asText() + ": " + scenario.path("label").asText("success"), () -> {
                initialize();
                gitlab.script(scenario.get("steps"));
                JsonNode result = client.call(scenario.get("name").asText(), scenario.get("arguments"));
                gitlab.verify(scenario.get("steps").size());
                assertEquals(scenario.has("error"), result.path("isError").asBoolean(), result::toString);
                JsonNode payload = result.get("structuredContent");
                if (scenario.has("error")) {
                    assertEquals(scenario.get("error"), payload.get("code"), result::toString);
                }
                if (scenario.has("messageContains")) {
                    assertTrue(payload.path("message").asText().contains(scenario.get("messageContains").asText()), result::toString);
                }
                scenario.path("expected").properties().forEach(entry -> {
                    JsonNode expected = entry.getValue();
                    if (expected.isTextual() && expected.asText().startsWith("$GITLAB")) {
                        expected = JSON.getNodeFactory().textNode(expected.asText().replace("$GITLAB", gitlab.url()));
                    }
                    assertEquals(expected, payload.at(entry.getKey()), entry.getKey());
                });
            }));
        }
        return tests;
    }

    @Test
    void catalogHasExactlyTheDocumentedToolsAndObjectSchemas() throws Exception {
        for (JsonNode tool : client.verifiedTools()) {
            String name = tool.get("name").asText();
            var rows = java.nio.file.Files.readString(java.nio.file.Path.of("README.md")).lines()
                    .filter(line -> line.startsWith("|") && line.contains("`" + name + "`")).toList();
            assertEquals(1, rows.size(), "README entry for " + name);
            var names = java.util.regex.Pattern.compile("`([a-zA-Z][a-zA-Z0-9_]*)`").matcher(rows.getFirst());
            while (names.find()) {
                if (!names.group(1).equals(name)) {
                    assertTrue(tool.at("/inputSchema/properties").has(names.group(1)),
                            "Unknown README argument " + names.group(1) + " for " + name);
                }
            }
            assertEquals("object", tool.at("/inputSchema/type").asText());
            assertEquals("object", tool.at("/outputSchema/type").asText());
            assertTrue(tool.at("/outputSchema/additionalProperties").asBoolean());
            assertFalse(tool.path("description").asText().isBlank());
            if (tool.get("name").asText().equals("gitlab_create_issue")) {
                var required = new HashSet<String>();
                tool.at("/inputSchema/required").forEach(value -> required.add(value.asText()));
                assertEquals(java.util.Set.of("projectFullPath", "title"), required);
                assertEquals("string", tool.at("/inputSchema/properties/title/type").asText());
                assertEquals("array", tool.at("/inputSchema/properties/labels/type").asText());
            }
        }
    }

    @Test
    void attachmentSchemasAndInvalidArguments() throws Exception {
        gitlab.script(JSON.createArrayNode());
        for (JsonNode tool : client.verifiedTools()) {
            String name = tool.path("name").asText();
            if (!Set.of("gitlab_create_issue", "gitlab_create_issue_note").contains(name)) {
                continue;
            }
            JsonNode schema = tool.path("inputSchema");
            JsonNode files = resolveSchema(schema, schema.at("/properties/attachments"));
            assertEquals("array", files.path("type").asText());
            JsonNode file = resolveSchema(schema, files.path("items"));
            Set<String> required = new HashSet<>();
            file.path("required").forEach(field -> required.add(field.asText()));
            assertEquals(Set.of("fileName", "contentBase64"), required);
            for (String field : required) {
                assertEquals("string", file.at("/properties/" + field + "/type").asText());
            }
            Map<String, Object> args = new HashMap<>();
            args.put("projectFullPath", "team/project");
            if (name.equals("gitlab_create_issue")) {
                args.put("title", "Title");
            } else {
                args.put("iid", 7);
                args.put("body", "Comment");
            }
            for (Object invalid : List.of("file:abc", List.of(5), java.util.Collections.singletonList(null),
                    List.of(Map.of("fileName", "a.txt", "contentBase64", 42)),
                    List.of(Map.of("fileName", "a.txt", "contentBase64", "YQ==", "extra", true)))) {
                args.put("attachments", invalid);
                JsonNode result = client.request("tools/call", Map.of("name", name, "arguments", args)).path("result");
                assertTrue(result.path("isError").asBoolean(), result::toString);
                assertFalse(result.has("structuredContent"), result::toString);
                assertTrue(result.at("/content/0/text").asText().contains("attachments"), result::toString);
                assertFalse(result.toString().contains("YQ=="));
            }
        }
        gitlab.verify(0);
    }

    @Test
    void invalidMcpCallsNeverReachGitLab() throws Exception {
        gitlab.script(JSON.createArrayNode());
        for (var params : List.of(
                Map.of("name", "gitlab_create_issue", "arguments", Map.of("projectFullPath", "team/project")),
                Map.of("name", "gitlab_list_project_issues", "arguments", Map.of("projectFullPath", "team/project", "state", "invalid")),
                Map.of("name", "gitlab_get_issue", "arguments", Map.of("projectFullPath", "team/project", "iid", "not-a-number")),
                Map.of("name", "does_not_exist", "arguments", Map.of()))) {
            JsonNode response = client.request("tools/call", params);
            if (params.get("name").equals("does_not_exist")) {
                assertEquals(-32602, response.path("error").path("code").asInt(), response::toString);
            } else {
                assertTrue(response.at("/result/isError").asBoolean(), response::toString);
                assertFalse(response.at("/result/content/0/text").asText().isBlank(), response::toString);
            }
        }
        gitlab.verify(0);
    }

    @Test
    void restToolUsesRealTransportAndNormalizesGitLabResponse() throws Exception {
        gitlab.script(JSON.readTree("""
                [{"method":"GET","path":"/api/v4/projects/team%2Fproject/repository/tags",
                  "query":{"per_page":"20"},"response":[{"name":"v1","target":"abc","message":"release","protected":true}]}]
                """));
        JsonNode result = client.call("gitlab_list_tags", Map.of("projectFullPath", "team/project"));
        assertFalse(result.path("isError").asBoolean(), result::toString);
        assertEquals("v1", result.at("/structuredContent/items/0/name").asText());
        gitlab.verify(1);
    }

    @Test
    void milestoneToolsPublishParentGroupWordingWithoutSchemaChanges() throws Exception {
        gitlab.script(JSON.createArrayNode());

        Map<String, JsonNode> tools = new HashMap<>();
        client.verifiedTools().forEach(tool -> tools.put(tool.path("name").asText(), tool));
        JsonNode list = tools.get("gitlab_list_project_milestones").path("inputSchema");
        assertEquals("string", list.path("properties").path("projectFullPath").path("type").asText());
        assertEquals("integer", list.path("properties").path("items").path("type").asText());
        assertEquals("string", list.path("properties").path("afterCursor").path("type").asText());
        assertTrue(tools.get("gitlab_list_project_milestones").path("description").asText().contains("parent group"));
        assertTrue(tools.get("gitlab_create_issue").path("inputSchema").path("properties").path("milestone").path("description").asText().contains("parent group"));
        assertTrue(tools.get("gitlab_assign_issue_milestone").path("inputSchema").path("properties").path("milestone").path("description").asText().contains("parent group"));
        gitlab.verify(0);
    }

    @Test
    void issueStateToolsPublishOnlyRequiredStringPathAndIntegerIid() throws Exception {
        gitlab.script(JSON.createArrayNode());

        Map<String, JsonNode> tools = new java.util.HashMap<>();
        client.verifiedTools().forEach(tool -> tools.put(tool.path("name").asText(), tool));
        for (String tool : List.of("gitlab_close_issue", "gitlab_reopen_issue")) {
            JsonNode schema = tools.get(tool).path("inputSchema");
            Set<String> required = new HashSet<>();
            schema.path("required").forEach(parameter -> required.add(parameter.asText()));
            assertEquals(Set.of("projectFullPath", "iid"), required);
            JsonNode properties = schema.path("properties");
            assertEquals(2, properties.size());
            assertEquals("string", properties.path("projectFullPath").path("type").asText());
            assertEquals("integer", properties.path("iid").path("type").asText());
        }
        gitlab.verify(0);
    }

    @Test
    void repositoryWritesPublishTypedInputSchemas() throws Exception {
        gitlab.script(JSON.createArrayNode());
        Map<String, JsonNode> tools = new HashMap<>();
        client.verifiedTools().forEach(tool -> tools.put(tool.path("name").asText(), tool));
        for (String name : List.of("gitlab_create_branch", "gitlab_delete_branch")) {
            JsonNode schema = tools.get(name).path("inputSchema");
            Set<String> required = new HashSet<>();
            schema.path("required").forEach(field -> required.add(field.asText()));
            assertEquals(name.equals("gitlab_create_branch")
                    ? Set.of("projectFullPath", "branchName", "ref")
                    : Set.of("projectFullPath", "branchName"), required);
            schema.path("properties").forEach(field -> assertEquals("string", field.path("type").asText()));
        }

        JsonNode schema = tools.get("gitlab_create_commit").path("inputSchema");
        Set<String> required = new HashSet<>();
        schema.path("required").forEach(field -> required.add(field.asText()));
        assertEquals(Set.of("projectFullPath", "branch", "commitMessage", "actions"), required);
        for (String field : List.of("projectFullPath", "branch", "commitMessage", "authorName", "authorEmail")) {
            assertEquals("string", schema.at("/properties/" + field + "/type").asText());
        }
        JsonNode actions = resolveSchema(schema, schema.at("/properties/actions"));
        assertEquals("array", actions.path("type").asText());
        JsonNode action = resolveSchema(schema, actions.path("items"));
        assertEquals("object", action.path("type").asText());
        Set<String> requiredAction = new HashSet<>();
        action.path("required").forEach(field -> requiredAction.add(field.asText()));
        assertEquals(Set.of("action", "filePath"), requiredAction);
        assertEquals("string", action.at("/properties/filePath/type").asText());
        Set<String> kinds = new HashSet<>();
        resolveSchema(schema, action.at("/properties/action")).path("enum")
                .forEach(value -> kinds.add(value.asText()));
        assertEquals(Set.of("create", "update", "delete", "move"), kinds);
        Set<String> encodings = new HashSet<>();
        resolveSchema(schema, action.at("/properties/encoding")).path("enum")
                .forEach(value -> encodings.add(value.asText()));
        assertEquals(Set.of("text", "base64"), encodings);
        gitlab.verify(0);
    }

    private JsonNode resolveSchema(JsonNode root, JsonNode node) {
        while (node.has("$ref")) {
            String reference = node.path("$ref").asText();
            assertTrue(reference.startsWith("#/"), "Expected a local schema reference");
            node = root.at(reference.substring(1));
        }
        return node;
    }

    @Test
    void issueStateToolsRejectInvalidArgumentTypesBeforeConversion() throws Exception {
        gitlab.script(JSON.createArrayNode());

        for (String tool : List.of("gitlab_close_issue", "gitlab_reopen_issue")) {
            for (Object invalidIid : List.of(7.5, 2147483648L, "7", true, List.of(7), Map.of("id", 7))) {
                JsonNode result = client.request("tools/call", Map.of("name", tool, "arguments", Map.of("projectFullPath", "team/project", "iid", invalidIid))).path("result");
                assertTrue(result.path("isError").asBoolean());
                assertEquals("Invalid argument [iid] - expected integer",
                        result.path("content").path(0).path("text").asText());
            }

            JsonNode invalidPath = client.request("tools/call", Map.of("name", tool, "arguments", Map.of("projectFullPath", 123, "iid", 7))).path("result");
            assertTrue(invalidPath.path("isError").asBoolean());
            assertEquals("Invalid argument [projectFullPath] - expected string",
                    invalidPath.path("content").path(0).path("text").asText());

            JsonNode validIid = client.request("tools/call", Map.of("name", tool, "arguments", Map.of("projectFullPath", "bad", "iid", Integer.MAX_VALUE))).path("result");
            assertTrue(validIid.path("isError").asBoolean());
            assertEquals("VALIDATION_ERROR", validIid.path("structuredContent").path("code").asText());
        }
        gitlab.verify(0);
    }

    @Test
    void issueStateToolsRequireBothArguments() throws Exception {
        gitlab.script(JSON.createArrayNode());

        for (String tool : List.of("gitlab_close_issue", "gitlab_reopen_issue")) {
            for (Map<String, Object> arguments : List.of(
                    Map.<String, Object>of("projectFullPath", "team/project"),
                    Map.<String, Object>of("iid", 7))) {
                String missing = arguments.containsKey("iid") ? "projectFullPath" : "iid";
                JsonNode result = client.request("tools/call", Map.of("name", tool, "arguments", arguments)).path("result");
                assertTrue(result.path("isError").asBoolean());
                assertTrue(result.path("content").path(0).path("text").asText()
                        .contains("Missing required argument: " + missing));
            }
        }
        gitlab.verify(0);
    }

    @Test
    void branchToolsValidateRequiredArguments() throws Exception {
        gitlab.script(JSON.createArrayNode());

        JsonNode missingRef = client.request("tools/call", Map.of("name", "gitlab_create_branch", "arguments", Map.of("projectFullPath", "team/project", "branchName", "feature/topic"))).path("result");
        assertTrue(missingRef.path("isError").asBoolean());
        assertTrue(missingRef.path("content").path(0).path("text").asText().contains("Missing required argument: ref"));

        JsonNode blankBranch = client.request("tools/call", Map.of("name", "gitlab_delete_branch", "arguments", Map.of("projectFullPath", "team/project", "branchName", " "))).path("result");
        assertTrue(blankBranch.path("isError").asBoolean());
        assertEquals("VALIDATION_ERROR", blankBranch.path("structuredContent").path("code").asText());
        gitlab.verify(0);
    }

    @Test
    void commitToolSeparatesConversionErrorsFromSemanticValidation() throws Exception {
        gitlab.script(JSON.createArrayNode());

        JsonNode missingActions = client.request("tools/call", Map.of("name", "gitlab_create_commit", "arguments", Map.of(
                "projectFullPath", "team/project", "branch", "feature/topic", "commitMessage", "test"))).path("result");
        assertTrue(missingActions.path("isError").asBoolean());
        assertTrue(missingActions.path("content").path(0).path("text").asText()
                .contains("Missing required argument: actions"));

        for (Map<String, Object> invalidAction : List.of(
                Map.<String, Object>of("action", "sensitive-invalid-action", "filePath", "example.txt"),
                Map.<String, Object>of("action", 0, "filePath", "example.txt"),
                Map.<String, Object>of("action", "create", "filePath", 123, "content", "sensitive-file-content"),
                Map.<String, Object>of("action", "create", "filePath", "example.txt", "content", "text", "typo", true))) {
            JsonNode result = callCommit(client, invalidAction);
            assertTrue(result.path("isError").asBoolean());
            assertEquals("Invalid argument [actions] - unable to convert value",
                    result.path("content").path(0).path("text").asText());
        }

        JsonNode semanticError = callCommit(client, Map.of(
                "action", "move", "filePath", "target.txt", "encoding", "base64"));
        assertTrue(semanticError.path("isError").asBoolean());
        assertEquals("VALIDATION_ERROR", semanticError.path("structuredContent").path("code").asText());
        gitlab.verify(0);
    }

    @Test
    void commitToolRejectsWrongTopLevelTypesAndUnsupportedArgumentsBeforeRest() throws Exception {
        gitlab.script(JSON.createArrayNode());

        Map<String, Object> validArguments = Map.of("projectFullPath", "team/project",
                "branch", "feature/topic", "commitMessage", "test",
                "actions", List.of(Map.of("action", "create", "filePath", "test.txt", "content", "payload")));

        Map<String, Object> invalidFields = Map.of("projectFullPath", 123, "branch", 123,
                "commitMessage", true, "authorName", 123, "authorEmail", false, "actions",
                Map.of("action", "create", "filePath", "test.txt", "content", "payload"));
        for (var field : invalidFields.entrySet()) {
            Map<String, Object> arguments = new HashMap<>(validArguments);
            arguments.put(field.getKey(), field.getValue());
            String expectedType = field.getKey().equals("actions") ? "array" : "string";
            assertCommitInputError(client, arguments,
                    "Invalid argument [%s] - expected %s".formatted(field.getKey(), expectedType));
        }
        for (String field : List.of("force", "startSha", "startBranch", "startProject", "unknownField")) {
            Map<String, Object> arguments = new HashMap<>(validArguments);
            arguments.put(field, true);
            assertCommitInputError(client, arguments, "Invalid argument - unsupported field");
        }
        gitlab.verify(0);
    }

    private void assertCommitInputError(McpTestClient client, Map<String, Object> arguments, String message)
            throws Exception {
        JsonNode result = client.request("tools/call", Map.of("name", "gitlab_create_commit", "arguments", arguments)).path("result");
        assertTrue(result.path("isError").asBoolean());
        assertEquals(message, result.path("content").path(0).path("text").asText());
        gitlab.verify(0);
    }

    private JsonNode callCommit(McpTestClient client, Map<String, Object> action) throws Exception {
        return client.request("tools/call", Map.of("name", "gitlab_create_commit", "arguments", Map.of("projectFullPath", "team/project",
                "branch", "feature/topic", "commitMessage", "test", "actions", List.of(action)))).path("result");
    }
}
