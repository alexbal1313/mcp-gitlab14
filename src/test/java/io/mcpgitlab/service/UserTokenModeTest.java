package io.mcpgitlab.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkiverse.mcp.server.ToolResponse;
import io.mcpgitlab.client.GitLabRestReadClient;
import io.mcpgitlab.client.GitLabRestWriteClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code user} mode against a local GitLab HTTP stand: the token of each call reaches GitLab as
 * {@code Authorization: Bearer}, GitLab is not called without a token, and 401/403 are
 * distinguished in both modes.
 */
class UserTokenModeTest {

    private static final String PROJECT = "group/project";
    private static final int IID = 7;
    private static final String CLOSED_ISSUE = """
            {"id":99, "iid":7, "title":"Example", "state":"closed", "web_url":"https://gitlab.example/i/7"}
            """;

    private final GitLabWriteService service = new GitLabWriteService();
    private final Queue<String> authorizations = new ConcurrentLinkedQueue<>();
    private volatile int status = 200;
    private volatile String body = CLOSED_ISSUE;
    private volatile String header;
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        service.objectMapper = new ObjectMapper();
        service.tokenProvider = GitLabTokenProvider.user(() -> header);
        service.gitLabRestWriteClient = new LocalRestClient("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsTokenOfEachCallAsBearer() {
        header = "Bearer user-a";
        assertFalse(service.closeIssue(PROJECT, IID).isError());
        header = "Bearer user-b";
        assertFalse(service.closeIssue(PROJECT, IID).isError());
        assertEquals(List.of("Bearer user-a", "Bearer user-b"), List.copyOf(authorizations));
    }

    @Test
    void missingTokenDoesNotContactGitLab() {
        for (String value : new String[]{null, "", "Bearer ", "Basic abc", "user-a"}) {
            header = value;
            JsonNode payload = payload(service.closeIssue(PROJECT, IID));
            assertEquals("CONNECTION_REQUIRED", payload.path("code").asText());
            assertEquals("missing_token", payload.path("details").path("reason").asText());
            assertEquals("GitLab connection required", payload.path("message").asText());
        }
        assertTrue(authorizations.isEmpty());
    }

    @Test
    void rejectedTokenRequiresConnectionAndForbiddenStaysAccessDenied() {
        header = "Bearer revoked-secret";
        status = 401;
        body = "{\"message\":\"401 Unauthorized\"}";
        ToolResponse rejected = service.closeIssue(PROJECT, IID);
        JsonNode payload = payload(rejected);
        assertEquals("CONNECTION_REQUIRED", payload.path("code").asText());
        assertEquals("token_rejected", payload.path("details").path("reason").asText());
        assertFalse(rejected.toString().contains("revoked-secret"));
        assertFalse(payload.toString().contains("revoked-secret"));

        status = 403;
        body = "{\"message\":\"403 Forbidden\"}";
        assertEquals("ACCESS_DENIED", payload(service.closeIssue(PROJECT, IID)).path("code").asText());
    }

    @Test
    void serviceModeRejectedTokenIsAuthFailed() {
        service.tokenProvider = GitLabTokenProvider.service("svc-secret");
        status = 401;
        body = "{\"message\":\"401 Unauthorized\"}";
        JsonNode payload = payload(service.closeIssue(PROJECT, IID));
        assertEquals("AUTH_FAILED", payload.path("code").asText());
        assertEquals("GitLab service token was rejected", payload.path("message").asText());
        assertFalse(payload.toString().contains("svc-secret"));
        assertEquals(List.of("Bearer svc-secret"), List.copyOf(authorizations));
    }

    @Test
    void graphQLChecksUserTokenBeforeQuery() {
        GitLabReadService read = new GitLabReadService();
        read.objectMapper = new ObjectMapper();
        read.tokenProvider = GitLabTokenProvider.user(() -> header);
        read.restClient = new LocalReadClient("http://127.0.0.1:" + server.getAddress().getPort());
        Queue<String> graphQL = new ConcurrentLinkedQueue<>();
        read.graphQLClient = (authorization, request) -> {
            graphQL.add(authorization);
            return Map.<String, Object>of("data", Map.of("project", Map.of("id", "gid://gitlab/Project/1", "name", "p",
                    "fullPath", PROJECT)));
        };

        // GitLab GraphQL would run the query with a revoked token anonymously; the REST check returns 401.
        header = "Bearer revoked";
        status = 401;
        body = "{\"message\":\"401 Unauthorized\"}";
        JsonNode rejected = read.objectMapper.valueToTree(read.getProject(PROJECT).structuredContent());
        assertEquals("CONNECTION_REQUIRED", rejected.path("code").asText());
        assertEquals("token_rejected", rejected.path("details").path("reason").asText());
        assertTrue(graphQL.isEmpty());

        header = "Bearer valid";
        status = 200;
        body = "{\"id\":1,\"username\":\"user\"}";
        assertFalse(read.getProject(PROJECT).isError());
        assertEquals(List.of("Bearer valid"), List.copyOf(graphQL));
        assertEquals(List.of("Bearer revoked", "Bearer valid"), List.copyOf(authorizations));
    }

    @Test
    void serviceModeGraphQLHasNoExtraCheck() {
        GitLabReadService read = new GitLabReadService();
        read.objectMapper = new ObjectMapper();
        read.tokenProvider = GitLabTokenProvider.service("svc");
        read.restClient = new LocalReadClient("http://127.0.0.1:" + server.getAddress().getPort());
        read.graphQLClient = (authorization, request) -> Map.<String, Object>of("data", Map.of("project",
                Map.of("id", "gid://gitlab/Project/1", "name", "p", "fullPath", PROJECT)));
        assertFalse(read.getProject(PROJECT).isError());
        assertTrue(authorizations.isEmpty());
    }

    @Test
    void authFailureLogLineHasNoToken() {
        GitLabServiceBase.GitLabException missing = GitLabTokenProvider.connectionRequired("missing_token");
        assertEquals("GitLab auth refused: mode=user, operation=closeIssue, code=CONNECTION_REQUIRED, reason=no token",
                GitLabServiceBase.authFailureLogLine("user", "closeIssue", missing));
        GitLabServiceBase.GitLabException rejected = GitLabTokenProvider.connectionRequired("token_rejected");
        assertEquals("GitLab auth refused: mode=user, operation=closeIssue, code=CONNECTION_REQUIRED, "
                        + "reason=GitLab returned 401",
                GitLabServiceBase.authFailureLogLine("user", "closeIssue", rejected));
        GitLabServiceBase.GitLabException failed = GitLabTokenProvider.service("svc-secret").unauthorized();
        String line = GitLabServiceBase.authFailureLogLine("service", "closeIssue", failed);
        assertEquals("GitLab auth refused: mode=service, operation=closeIssue, code=AUTH_FAILED, "
                + "reason=GitLab returned 401", line);
        assertFalse(line.contains("svc-secret"));
    }

    private JsonNode payload(ToolResponse response) {
        assertTrue(response.isError());
        return service.objectMapper.valueToTree(response.structuredContent());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    private static final class LocalReadClient extends GitLabRestReadClient {
        private LocalReadClient(String baseUri) {
            this.baseUri = baseUri;
        }
    }

    private static final class LocalRestClient extends GitLabRestWriteClient {
        private LocalRestClient(String baseUri) {
            this.baseUri = baseUri;
        }
    }
}
