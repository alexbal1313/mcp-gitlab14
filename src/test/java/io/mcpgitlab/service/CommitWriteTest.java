package io.mcpgitlab.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkiverse.mcp.server.ToolResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.mcpgitlab.client.CommitTimeoutClient;
import io.mcpgitlab.client.GitLabRestReadClient;
import io.mcpgitlab.client.GitLabRestWriteClient;
import io.mcpgitlab.dto.CommitAction;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static io.mcpgitlab.dto.CommitAction.Encoding.base64;
import static io.mcpgitlab.dto.CommitAction.Kind.create;
import static io.mcpgitlab.dto.CommitAction.Kind.delete;
import static io.mcpgitlab.dto.CommitAction.Kind.move;
import static io.mcpgitlab.dto.CommitAction.Kind.update;

/** Verifies batch commit validation and requests against a local GitLab stub. */
class CommitWriteTest {

    private static final String PROJECT = "group/subgroup/project";
    private static final String BRANCH = "feature/topic";
    private static final String REPOSITORY_PATH = "/api/v4/projects/group%2Fsubgroup%2Fproject/repository/";
    private static final String BRANCH_PATH = REPOSITORY_PATH + "branches/feature%2Ftopic";
    private static final String COMMIT_PATH = REPOSITORY_PATH + "commits";
    private static final String SHA = "7b5c3cc8be40ee161ae89a06bba6229da1032a0c";
    private static final String PREVIOUS_SHA = "ae1d9fb46aa2b07ee9836d49862ec4e2c46fbbba";
    private static final String COMMIT = """
            {
                "id": "%s", "short_id": "7b5c3cc8", "title": "Batch", "message": "Batch",
                "author_name": "Author", "author_email": "author@example.com",
                "authored_date": "2026-12-02T10:00:00Z", "committed_date": "2026-12-02T10:00:00Z",
                "parent_ids": ["%s"], "web_url": "https://gitlab.example/commit"
            }
            """.formatted(SHA, PREVIOUS_SHA);

    private final ObjectMapper json = new ObjectMapper();
    private final GitLabWriteService service = new GitLabWriteService();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private volatile Response branchResponse = new Response(200, "{\"name\":\"feature/topic\"}");
    private volatile Response commitResponse = new Response(201, COMMIT);
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        service.objectMapper = json;
        service.tokenProvider = GitLabTokenProvider.service("test-token");
        service.gitLabRestReadClient = new LocalReadClient(endpoint);
        service.gitLabRestWriteClient = new LocalWriteClient(endpoint);
    }

    @AfterEach
    void stopStub() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsOneOrderedPackageAndNormalizesCreatedCommit() throws IOException {
        ToolResponse response = service.createCommit(PROJECT, BRANCH, "Batch", new CommitAction[]{
                new CommitAction(create, "data/new.bin", null, "AAH/", base64, null),
                new CommitAction(update, "edit.txt", null, "", null, PREVIOUS_SHA),
                new CommitAction(delete, "old.txt", null, null, null, PREVIOUS_SHA),
                new CommitAction(move, "renamed.txt", "original.txt", null, null, PREVIOUS_SHA),
                new CommitAction(move, "empty.txt", "other.txt", "", null, null)
        }, "Author", "author@example.com");

        assertFalse(response.isError());
        JsonNode commit = json.valueToTree(response.structuredContent());
        assertEquals(json.readTree("""
                {
                    "sha": "%s", "shortId": "7b5c3cc8", "title": "Batch", "message": "Batch",
                    "authorName": "Author", "authorEmail": "author@example.com",
                    "authoredDate": "2026-12-02T10:00:00Z", "committedDate": "2026-12-02T10:00:00Z",
                    "parentIds": ["%s"], "webUrl": "https://gitlab.example/commit"
                }
                """.formatted(SHA, PREVIOUS_SHA)), commit);
        assertTransport("GET", "POST");
        assertEquals(BRANCH_PATH, requests.element().path());
        Request post = List.copyOf(requests).getLast();
        assertEquals(COMMIT_PATH, post.path());
        assertEquals(json.readTree("""
                {
                    "branch": "feature/topic", "commit_message": "Batch",
                    "author_name": "Author", "author_email": "author@example.com",
                    "actions": [
                        {"action":"create","file_path":"data/new.bin","content":"AAH/","encoding":"base64"},
                        {"action":"update","file_path":"edit.txt","content":"","last_commit_id":"%s"},
                        {"action":"delete","file_path":"old.txt","last_commit_id":"%s"},
                        {"action":"move","file_path":"renamed.txt","previous_path":"original.txt","last_commit_id":"%s"},
                        {"action":"move","file_path":"empty.txt","previous_path":"other.txt","content":""}
                    ]
                }
                """.formatted(PREVIOUS_SHA, PREVIOUS_SHA, PREVIOUS_SHA)), json.readTree(post.body()));
    }

    @Test
    void omittedAuthorFieldsAreNotSent() throws IOException {
        assertFalse(createOne().isError());
        JsonNode body = json.readTree(List.copyOf(requests).getLast().body());
        assertFalse(body.has("author_name"));
        assertFalse(body.has("author_email"));
        assertFalse(body.has("force"));
    }

    @Test
    void rejectsWholeInvalidPackageBeforeAnyRestRequest() {
        assertError("VALIDATION_ERROR", service.createCommit("group", BRANCH, "Batch",
                new CommitAction[]{createFile()}, null, null));
        assertError("VALIDATION_ERROR", service.createCommit(PROJECT, " ", "Batch",
                new CommitAction[]{createFile()}, null, null));
        assertError("VALIDATION_ERROR", service.createCommit(PROJECT, BRANCH, " ",
                new CommitAction[]{createFile()}, null, null));
        for (CommitAction[] actions : List.of(
                new CommitAction[]{},
                new CommitAction[]{null},
                new CommitAction[]{new CommitAction(null, "target.txt", null, null, null, null)},
                new CommitAction[]{createFile(), new CommitAction(move, "renamed.txt", "example.txt", null, null, null)},
                new CommitAction[]{new CommitAction(move, "same.txt", "same.txt", null, null, null)},
                new CommitAction[]{new CommitAction(move, "renamed.txt", null, null, null, null)},
                new CommitAction[]{new CommitAction(delete, "example.txt", null, "", null, null)},
                new CommitAction[]{new CommitAction(update, "example.txt", null, null, null, null)},
                new CommitAction[]{new CommitAction(move, "renamed.txt", "old.txt", null, base64, null)},
                new CommitAction[]{new CommitAction(create, "data.bin", null, "?", base64, null)},
                new CommitAction[]{new CommitAction(create, "data.bin", null, "", null, PREVIOUS_SHA)})) {
            assertError("VALIDATION_ERROR", service.createCommit(PROJECT, BRANCH, "Batch", actions, null, null));
        }
        for (String path : List.of("", "/a", "C:/a", "../a", "a/./b", "a//b", "a/")) {
            CommitAction action = new CommitAction(create, path, null, "", null, null);
            assertError("VALIDATION_ERROR", service.createCommit(PROJECT, BRANCH, "Batch",
                    new CommitAction[]{action}, null, null));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void stopsAfterFailedBranchCheck() {
        branchResponse = new Response(404, "{}");
        assertError("NOT_FOUND", createOne());
        branchResponse = new Response(403, "{}");
        assertError("ACCESS_DENIED", createOne());
        branchResponse = new Response(200, "{\"name\":\"another-branch\"}");
        assertError("GITLAB_ERROR", createOne());
        assertTransport("GET", "GET", "GET");
    }

    @Test
    void mapsWriteConflictAndRejectsSuccessWithoutCommitSha() {
        commitResponse = new Response(400, "{\"message\":\"File changed after reading\"}");
        CommitAction action = new CommitAction(update, "edited.txt", null, "new", null, PREVIOUS_SHA);
        JsonNode conflict = assertError("VALIDATION_ERROR", service.createCommit(PROJECT, BRANCH, "Batch",
                new CommitAction[]{action}, null, null));
        assertTrue(conflict.path("message").asText().contains("File changed after reading"));
        commitResponse = new Response(403, "{}");
        assertError("ACCESS_DENIED", createOne());
        commitResponse = new Response(201, "{}");
        assertError("GITLAB_ERROR", createOne());
        commitResponse = new Response(201, "null");
        assertError("GITLAB_ERROR", createOne());
        commitResponse = new Response(202, COMMIT);
        assertError("GITLAB_ERROR", createOne());
        assertTransport("GET", "POST", "GET", "POST", "GET", "POST", "GET", "POST", "GET", "POST");
    }

    @Test
    void doesNotRetryCommitAfterTransportTimeout() {
        CommitTimeoutClient timeoutClient = new CommitTimeoutClient();
        service.gitLabRestWriteClient = timeoutClient;
        assertError("GITLAB_ERROR", createOne());
        assertEquals(1, timeoutClient.attempts());
        assertTransport("GET");
    }

    private ToolResponse createOne() {
        return service.createCommit(PROJECT, BRANCH, "Batch", new CommitAction[]{createFile()}, null, null);
    }

    private CommitAction createFile() {
        return new CommitAction(create, "example.txt", null, "hello", null, null);
    }

    private void assertTransport(String... sequence) {
        assertEquals(List.of(sequence), requests.stream().map(Request::method).toList());
    }

    private JsonNode assertError(String code, ToolResponse result) {
        assertTrue(result.isError());
        JsonNode payload = json.valueToTree(result.structuredContent());
        assertEquals(code, payload.path("code").asText());
        return payload;
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Request(method, exchange.getRequestURI().getRawPath(), body));
            Response response = "GET".equals(method) ? branchResponse : commitResponse;
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private static final class LocalReadClient extends GitLabRestReadClient {
        private LocalReadClient(String endpoint) {
            baseUri = endpoint;
        }
    }

    private static final class LocalWriteClient extends GitLabRestWriteClient {
        private LocalWriteClient(String endpoint) {
            baseUri = endpoint;
        }
    }

    private record Request(String method, String path, String body) {
    }

    private record Response(int status, String body) {
    }
}
