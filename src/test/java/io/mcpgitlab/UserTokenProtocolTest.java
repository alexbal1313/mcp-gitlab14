package io.mcpgitlab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code user} mode at the MCP protocol level: the token from the {@code Authorization} header of
 * the {@code tools/call} request reaches GitLab as {@code Bearer}; {@code initialize} and
 * {@code tools/list} work without a token; a {@code tools/call} without a token never reaches
 * GitLab.
 */
@QuarkusTest
@QuarkusTestResource(GitLabTestResource.class)
@TestProfile(UserTokenProtocolTest.UserMode.class)
class UserTokenProtocolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final class UserMode implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("gitlab.auth.mode", "user", "gitlab.write.enabled", "false");
        }
    }

    @TestHTTPResource("/mcp")
    URI endpoint;
    GitLabStub gitlab;

    @Test
    void toolsListWithoutToken() throws Exception {
        gitlab.script(JSON.createArrayNode());
        try (var client = new McpTestClient(endpoint)) {
            client.initialize();
            JsonNode tools = client.request("tools/list", Map.of()).at("/result/tools");
            Set<String> names = new HashSet<>();
            tools.forEach(tool -> names.add(tool.get("name").asText()));
            assertEquals(34, names.size(), names::toString);
        }
        gitlab.verify(0);
    }

    @Test
    void eachCallUsesItsOwnToken() throws Exception {
        gitlab.expectAuthorization(null);
        gitlab.script(JSON.createArrayNode().add(userStep(200)).add(graphQLStep())
                .add(userStep(200)).add(graphQLStep()));
        try (var clientA = new McpTestClient(endpoint, Map.of("Authorization", "Bearer token-a"));
             var clientB = new McpTestClient(endpoint, Map.of("Authorization", "Bearer token-b"))) {
            clientA.initialize();
            clientB.initialize();
            assertFalse(clientA.call("gitlab_get_project", Map.of("projectFullPath", "team/project")).path("isError").asBoolean());
            assertFalse(clientB.call("gitlab_get_project", Map.of("projectFullPath", "team/project")).path("isError").asBoolean());
        }
        // Token check over REST /api/v4/user and the GraphQL query itself — both with the token of that call.
        assertEquals(List.of("Bearer token-a", "Bearer token-a", "Bearer token-b", "Bearer token-b"),
                gitlab.authorizations());
        gitlab.verify(4);
    }

    @Test
    void callWithoutTokenRequiresConnection() throws Exception {
        gitlab.script(JSON.createArrayNode());
        try (var client = new McpTestClient(endpoint)) {
            client.initialize();
            JsonNode result = client.request("tools/call",
                    Map.of("name", "gitlab_get_project", "arguments", Map.of("projectFullPath", "team/project")))
                    .path("result");
            assertTrue(result.path("isError").asBoolean());
            assertEquals("CONNECTION_REQUIRED", result.path("structuredContent").path("code").asText());
            assertEquals("missing_token", result.path("structuredContent").path("details").path("reason").asText());
        }
        gitlab.verify(0);
    }

    @Test
    void rejectedTokenStopsBeforeGraphQL() throws Exception {
        gitlab.expectAuthorization("Bearer revoked");
        gitlab.script(JSON.createArrayNode().add(userStep(401)));
        try (var client = new McpTestClient(endpoint, Map.of("Authorization", "Bearer revoked"))) {
            client.initialize();
            JsonNode result = client.request("tools/call",
                    Map.of("name", "gitlab_get_project", "arguments", Map.of("projectFullPath", "team/project")))
                    .path("result");
            assertTrue(result.path("isError").asBoolean());
            assertEquals("CONNECTION_REQUIRED", result.path("structuredContent").path("code").asText());
            assertEquals("token_rejected", result.path("structuredContent").path("details").path("reason").asText());
        }
        gitlab.verify(1);
    }

    private static JsonNode userStep(int status) {
        var step = JSON.createObjectNode();
        step.put("method", "GET");
        step.put("path", "/api/v4/user");
        step.put("status", status);
        step.set("response", status == 200 ? JSON.createObjectNode().put("id", 1).put("username", "user")
                : JSON.createObjectNode().put("message", "401 Unauthorized"));
        return step;
    }

    private static JsonNode graphQLStep() {
        var step = JSON.createObjectNode();
        step.put("method", "POST");
        step.put("path", "/api/graphql");
        step.put("operation", "Project");
        var variables = step.putObject("variables");
        variables.put("fullPath", "team/project");
        var project = JSON.createObjectNode().put("id", "gid://gitlab/Project/1").put("name", "p")
                .put("fullPath", "team/project");
        step.set("response", JSON.createObjectNode().set("data", JSON.createObjectNode().set("project", project)));
        return step;
    }
}