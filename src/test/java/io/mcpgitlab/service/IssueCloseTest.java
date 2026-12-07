package io.mcpgitlab.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkiverse.mcp.server.ToolResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.mcpgitlab.client.GitLabRestWriteClient;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies issue closing against a local GitLab HTTP stub. */
class IssueCloseTest {

    private static final String PROJECT = "group/subgroup/project";
    private static final int IID = 7;
    private static final String WEB_URL = "https://gitlab.example/group/subgroup/project/-/issues/7";
    private static final String CLOSED_ISSUE = """
            {"id":99, "iid":7, "title":"Example", "state":"closed", "web_url":"%s", "labels":["test"]}
            """.formatted(WEB_URL);

    private final GitLabWriteService service = new GitLabWriteService();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private volatile Response response;
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        service.objectMapper = new ObjectMapper();
        service.tokenProvider = GitLabTokenProvider.service("test-token");
        service.gitLabRestWriteClient = new LocalRestClient("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void closesIssueAndReturnsTheSameResultOnRepeat() {
        response = new Response(200, CLOSED_ISSUE);
        Map<String, Object> expected = Map.of("projectFullPath", PROJECT, "iid", IID,
                "title", "Example", "state", "closed", "webUrl", WEB_URL);

        ToolResponse first = service.closeIssue(PROJECT, IID);
        ToolResponse repeated = service.closeIssue(PROJECT, IID);
        assertFalse(first.isError());
        assertFalse(repeated.isError());
        assertEquals(expected, first.structuredContent());
        assertEquals(expected, repeated.structuredContent());

        Request close = new Request("PUT", URI.create("/api/v4/projects/group%2Fsubgroup%2Fproject/issues/7"),
                "Bearer test-token", "{\"state_event\":\"close\"}");
        assertEquals(List.of(close, close), List.copyOf(requests));
    }

    @Test
    void rejectsInvalidInputWithoutContactingGitLab() {
        for (String invalidPath : List.of("bad", "group//project", "group/ /project", "group/my project",
                "group/\tproject", "group/./project", "group/../project")) {
            assertError("VALIDATION_ERROR", service.closeIssue(invalidPath, IID));
        }
        assertError("VALIDATION_ERROR", service.closeIssue(PROJECT, null));
        assertError("VALIDATION_ERROR", service.closeIssue(PROJECT, 0));
        assertError("VALIDATION_ERROR", service.closeIssue(PROJECT, -1));
        assertTrue(requests.isEmpty());
    }

    @Test
    void mapsGitLabErrorsWithoutRetry() {
        response = new Response(401, "{\"message\":\"401 Unauthorized\"}");
        assertError("AUTH_FAILED", service.closeIssue(PROJECT, IID));
        response = new Response(403, "{\"message\":\"Forbidden\"}");
        assertError("ACCESS_DENIED", service.closeIssue(PROJECT, IID));
        response = new Response(404, "{\"message\":\"Issue Not Found\"}");
        assertError("NOT_FOUND", service.closeIssue(PROJECT, IID));
        assertEquals(3, requests.size());
    }

    @Test
    void reportsErrorWithoutConfirmationThatTheRequestedIssueIsClosed() {
        for (String body : List.of("null", "{\"iid\":7,\"state\":\"closed\"}", CLOSED_ISSUE.replace("closed", "opened"),
                CLOSED_ISSUE.replace("\"iid\":7", "\"iid\":8"))) {
            response = new Response(200, body);
            assertError("GITLAB_ERROR", service.closeIssue(PROJECT, IID));
        }
    }

    private void assertError(String code, ToolResponse result) {
        assertTrue(result.isError());
        JsonNode payload = service.objectMapper.valueToTree(result.structuredContent());
        assertEquals(code, payload.path("code").asText());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI(),
                    exchange.getRequestHeaders().getFirst("Authorization"), body));
            Response current = response;
            if (current == null) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            byte[] data = current.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(current.status(), data.length);
            exchange.getResponseBody().write(data);
        }
    }

    private static final class LocalRestClient extends GitLabRestWriteClient {
        private LocalRestClient(String baseUri) {
            this.baseUri = baseUri;
        }
    }

    private record Request(String method, URI uri, String token, String body) {
    }

    private record Response(int status, String body) {
    }
}
