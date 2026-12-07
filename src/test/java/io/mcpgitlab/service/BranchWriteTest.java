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

/** Verifies branch writes against a local GitLab HTTP stub. */
class BranchWriteTest {

    private static final String PROJECT = "group/subgroup/project";
    private static final String BRANCH = "feature/topic";
    private static final String BRANCHES_PATH = "/api/v4/projects/group%2Fsubgroup%2Fproject/repository/branches";
    private static final String SHA = "7b5c3cc8be40ee161ae89a06bba6229da1032a0c";
    private static final String BRANCH_JSON = """
            {
                "name":"feature/topic", "default":false, "protected":false, "merged":false,
                "developers_can_push":true, "developers_can_merge":false, "web_url":"branch-url",
                "commit":{"id":"%s", "short_id":"7b5c3cc8", "title":"init", "author_name":"Dev",
                          "authored_date":"2026-11-19T10:00:00Z", "committed_date":"2026-11-19T10:00:00Z",
                          "web_url":"commit-url"}
            }
            """.formatted(SHA);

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
    void createsBranchFromRefNameAndSha() throws IOException {
        response = new Response(201, BRANCH_JSON);
        JsonNode expected = service.objectMapper.readTree("""
                {
                    "name":"feature/topic", "default":false, "protected":false, "merged":false,
                    "developersCanPush":true, "developersCanMerge":false, "webUrl":"branch-url",
                    "commit":{"sha":"%s", "shortId":"7b5c3cc8", "title":"init", "authorName":"Dev",
                              "authoredDate":"2026-11-19T10:00:00Z", "committedDate":"2026-11-19T10:00:00Z",
                              "webUrl":"commit-url"}
                }
                """.formatted(SHA));

        for (String ref : List.of("release/base", SHA)) {
            ToolResponse created = service.createBranch(PROJECT, BRANCH, ref);
            assertFalse(created.isError());
            assertEquals(expected, service.objectMapper.valueToTree(created.structuredContent()));
        }
        assertEquals(List.of(
                new Request("POST", URI.create(BRANCHES_PATH + "?branch=feature%2Ftopic&ref=release%2Fbase")),
                new Request("POST", URI.create(BRANCHES_PATH + "?branch=feature%2Ftopic&ref=" + SHA))),
                List.copyOf(requests));
    }

    @Test
    void deletesBranchFromEmptyResponse() {
        response = new Response(204, "");
        ToolResponse deleted = service.deleteBranch(PROJECT, BRANCH);

        assertFalse(deleted.isError());
        assertEquals(Map.of("projectFullPath", PROJECT, "branchName", BRANCH, "deleted", true),
                deleted.structuredContent());
        assertEquals(List.of(new Request("DELETE", URI.create(BRANCHES_PATH + "/feature%2Ftopic"))),
                List.copyOf(requests));
    }

    @Test
    void rejectsInvalidInputBeforeSendingRequests() {
        assertError("VALIDATION_ERROR", service.createBranch("invalid-project", BRANCH, "main"));
        assertError("VALIDATION_ERROR", service.createBranch(PROJECT, " ", "main"));
        assertError("VALIDATION_ERROR", service.createBranch(PROJECT, BRANCH, " "));
        assertError("VALIDATION_ERROR", service.deleteBranch(PROJECT, ""));
        assertTrue(requests.isEmpty());
    }

    @Test
    void mapsGitLabErrorsWithoutRetry() {
        response = new Response(400, "{\"message\":\"Branch already exists\"}");
        ToolResponse duplicate = service.createBranch(PROJECT, BRANCH, "main");
        assertError("VALIDATION_ERROR", duplicate);
        JsonNode error = service.objectMapper.valueToTree(duplicate.structuredContent());
        assertTrue(error.path("message").asText().contains("Branch already exists"));

        response = new Response(404, "{\"message\":\"Branch Not Found\"}");
        assertError("NOT_FOUND", service.deleteBranch(PROJECT, BRANCH));

        response = new Response(403, "{\"message\":\"Forbidden\"}");
        assertError("ACCESS_DENIED", service.deleteBranch(PROJECT, BRANCH));
        assertEquals(3, requests.size());
    }

    @Test
    void unexpectedSuccessStatusDoesNotConfirmMutation() {
        response = new Response(202, "");

        assertError("GITLAB_ERROR", service.createBranch(PROJECT, BRANCH, "main"));
        assertError("GITLAB_ERROR", service.deleteBranch(PROJECT, BRANCH));
    }

    @Test
    void incompleteOrMismatchedBranchDoesNotConfirmCreation() {
        for (String body : List.of("null", "{}",
                "{\"name\":\"feature/topic\",\"commit\":{}}",
                "{\"name\":\"feature/topic\",\"commit\":{\"id\":\" \"}}",
                BRANCH_JSON.replace("feature/topic", "feature/other"))) {
            response = new Response(201, body);
            assertError("GITLAB_ERROR", service.createBranch(PROJECT, BRANCH, "main"));
        }
    }

    private void assertError(String code, ToolResponse result) {
        assertTrue(result.isError());
        JsonNode payload = service.objectMapper.valueToTree(result.structuredContent());
        assertEquals(code, payload.path("code").asText());
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI()));
            exchange.getRequestBody().readAllBytes();
            Response current = response;
            if (current == null) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            byte[] body = current.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(current.status(), body.length == 0 ? -1 : body.length);
            if (body.length > 0) {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private static final class LocalRestClient extends GitLabRestWriteClient {
        private LocalRestClient(String baseUri) {
            this.baseUri = baseUri;
        }
    }

    private record Request(String method, URI uri) {
    }

    private record Response(int status, String body) {
    }
}
