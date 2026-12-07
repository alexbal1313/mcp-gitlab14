package io.mcpgitlab;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code user} mode with writes enabled: {@code tools/list} without a token
 * publishes the same 54-tool set as in {@code service} mode.
 */
@QuarkusTest
@QuarkusTestResource(GitLabTestResource.class)
@TestProfile(UserTokenWriteEnabledTest.UserModeWriteEnabled.class)
class UserTokenWriteEnabledTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final class UserModeWriteEnabled implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of("gitlab.auth.mode", "user");
        }
    }

    @TestHTTPResource("/mcp")
    URI endpoint;
    GitLabStub gitlab;

    @Test
    void toolsListWithoutTokenPublishesAllTools() throws Exception {
        gitlab.script(JSON.createArrayNode());
        try (var client = new McpTestClient(endpoint)) {
            client.initialize();
            // verifiedTools() follows tools/list pagination and checks the documented catalog.
            var tools = client.verifiedTools();
            Set<String> names = new HashSet<>();
            tools.forEach(tool -> names.add(tool.get("name").asText()));
            assertEquals(54, names.size(), names::toString);
        }
        gitlab.verify(0);
    }
}
