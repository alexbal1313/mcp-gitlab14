package io.mcpgitlab.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkiverse.mcp.server.ToolResponse;
import io.mcpgitlab.client.GitLabRestClientBase;
import io.mcpgitlab.client.GitLabRestReadClient;
import io.mcpgitlab.client.GitLabRestWriteClient;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies milestone lookup across pages and write-branch safety. */
class MilestoneTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void resolvesSecondPageAndAllowsDuplicateId() {
        List<Map<String, Object>> first = new ArrayList<>();
        for (int id = 1; id <= 100; id++) {
            first.add(Map.of("id", id, "title", id == 100 ? "Closed" : "other-" + id, "state", "closed"));
        }
        FakeReadClient read = new FakeReadClient(List.of(
                response("2", first), response(null, List.of(Map.of("id", 7, "title", "Target"), Map.of("id", 7, "title", "Target")))));
        FakeWriteClient write = new FakeWriteClient();
        write.responseMilestoneTitle = "Target";
        GitLabWriteService service = service(read, write);

        ToolResponse result = service.createIssue("group/project", "title", null, null, " Target ");

        assertSuccess(result);
        assertMilestoneTitle(result, "Target");
        assertEquals(7, write.createMilestoneId);
        assertEquals(List.of(1, 2), read.pages);

        read.reset(List.of(response(null, List.of(Map.of("id", 100, "title", "Closed", "state", "closed")))));
        write.responseMilestoneTitle = "Closed";
        ToolResponse closed = service.assignIssueMilestone("group/project", 1, "Closed");
        assertSuccess(closed);
        assertMilestoneTitle(closed, "Closed");
        assertEquals(100, write.assignMilestoneId);
    }

    @Test
    void rejectsAmbiguityAfterLaterPageWithoutCreateOrAssign() {
        FakeReadClient read = new FakeReadClient(List.of(
                response("2", List.of(Map.of("id", 7, "title", "Target"))),
                response(null, List.of(Map.of("id", 8, "title", "Target")))));
        FakeWriteClient write = new FakeWriteClient();
        GitLabWriteService service = service(read, write);

        assertError("VALIDATION_ERROR", service.createIssue("group/project", "title", null, null, "Target"));
        assertEquals(0, write.createCalls);
        read.reset(List.of(response("2", List.of(Map.of("id", 7, "title", "Target"))),
                response(null, List.of(Map.of("id", 8, "title", "Target")))));
        assertError("VALIDATION_ERROR", service.assignIssueMilestone("group/project", 1, "Target"));
        assertEquals(0, write.assignCalls);
    }

    @Test
    void rejectsEveryMalformedPageAndDoesNotWrite() {
        List<String> invalidBodies = List.of("broken", "null", "[null]", "[{\"title\":\"Target\"}]",
                "[{\"id\":\"7\",\"title\":\"Target\"}]", "[{\"id\":null,\"title\":\"Target\"}]",
                "[{\"id\":7.0000000000000001,\"title\":\"Target\"}]", "[{\"id\":7.5,\"title\":\"Target\"}]",
                "[{\"id\":0,\"title\":\"Target\"}]", "[{\"id\":-1,\"title\":\"Target\"}]",
                "[{\"id\":2147483648,\"title\":\"Target\"}]");
        for (String body : invalidBodies) {
            List<GitLabRestClientBase.RestResponse> responses = List.of(
                    response("2", List.of(Map.of("id", 7, "title", "Target"))),
                    new GitLabRestClientBase.RestResponse(200, null, body));
            FakeWriteClient write = new FakeWriteClient();
            assertError("GITLAB_ERROR", service(new FakeReadClient(new ArrayList<>(responses)), write)
                    .createIssue("group/project", "title", null, null, "Target"));
            assertError("GITLAB_ERROR", service(new FakeReadClient(new ArrayList<>(responses)), write)
                    .assignIssueMilestone("group/project", 1, "Target"));
            assertEquals(0, write.createCalls);
            assertEquals(0, write.assignCalls);
        }
    }

    @Test
    void rejectsHttpAndPaginationFailuresIncludingRepeatedContent() {
        for (GitLabRestClientBase.RestResponse second : List.of(
                new GitLabRestClientBase.RestResponse(500, null, "error"),
                new GitLabRestClientBase.RestResponse(200, "abc", "[]"))) {
            assertNoWrite(List.of(response("2", List.of(Map.of("id", 7, "title", "Target"))), second));
        }
        for (String next : List.of("0", "-1", "1", "2147483648")) {
            assertNoWrite(List.of(response(next, List.of(Map.of("id", 7, "title", "Target")))));
        }
        List<Map<String, Object>> page = List.of(Map.of("id", 7, "title", "Target"));
        assertNoWrite(List.of(response("2", page), response("3", page)));
        assertNoWrite(List.of(response("2", page), new GitLabRestClientBase.RestResponse(200, "2", "[{\"id\":8,\"title\":\"Other\"}]")));
        assertNoWrite(List.of(response("2", page), new GitLabRestClientBase.RestResponse(200, "1", "[{\"id\":8,\"title\":\"Other\"}]")));
        assertNoWrite(List.of(response("2", page), new GitLabRestClientBase.RestResponse(200, null, "[ { \"title\" : \"Target\", \"id\" : 7 } ]")));
        FakeWriteClient write = new FakeWriteClient();
        GitLabWriteService sameId = service(new FakeReadClient(List.of(
                response("2", List.of(Map.of("id", 7, "title", "Target", "state", "opened"))),
                response(null, List.of(Map.of("id", 7, "title", "Target", "state", "closed"))))), write);
        assertSuccess(sameId.createIssue("group/project", "title", null, null, "Target"));
        assertEquals(7, write.createMilestoneId);
    }

    @Test
    void handlesMissingCaseAndUnsetMilestoneWithoutLookup() {
        FakeReadClient read = new FakeReadClient(List.of(response(null, List.of(Map.of("id", 7, "title", "Target")))));
        FakeWriteClient write = new FakeWriteClient();
        GitLabWriteService service = service(read, write);

        assertError("NOT_FOUND", service.createIssue("group/project", "title", null, null, "target"));
        assertEquals(0, write.createCalls);
        read.reset(List.of());
        ToolResponse noMilestoneCreate = service.createIssue("group/project", "title", null, null, null);
        assertSuccess(noMilestoneCreate);
        assertMilestoneTitle(noMilestoneCreate, null);
        ToolResponse blankCreate = service.createIssue("group/project", "title", null, null, " ");
        assertSuccess(blankCreate);
        assertMilestoneTitle(blankCreate, null);
        ToolResponse blankAssign = service.assignIssueMilestone("group/project", 1, " ");
        assertSuccess(blankAssign);
        assertMilestoneTitle(blankAssign, null);
        ToolResponse nullAssign = service.assignIssueMilestone("group/project", 1, null);
        assertSuccess(nullAssign);
        assertMilestoneTitle(nullAssign, null);
        assertEquals(0, read.pages.size());
        assertEquals(2, write.createCalls);
        assertEquals(2, write.assignCalls);
        assertEquals(null, write.assignMilestoneId);
    }

    @Test
    void resolvesCorrectIdForCreateAndAssign() {
        FakeReadClient read = new FakeReadClient(List.of(response(null, List.of(Map.of("id", 7, "title", "Target"))),
                response(null, List.of(Map.of("id", 7, "title", "Target")))));
        FakeWriteClient write = new FakeWriteClient();
        write.responseMilestoneTitle = "Target";
        GitLabWriteService service = service(read, write);
        assertSuccess(service.createIssue("group/project", "title", null, null, "Target"));
        read.reset(List.of(response(null, List.of(Map.of("id", 7, "title", "Target")))));
        assertSuccess(service.assignIssueMilestone("group/project", 1, "Target"));
        assertEquals(7, write.createMilestoneId);
        assertEquals(7, write.assignMilestoneId);
        assertEquals(1, write.createCalls);
        assertEquals(1, write.assignCalls);
    }

    private void assertNoWrite(List<GitLabRestClientBase.RestResponse> responses) {
        FakeWriteClient write = new FakeWriteClient();
        GitLabWriteService createService = service(new FakeReadClient(new ArrayList<>(responses)), write);
        GitLabWriteService assignService = service(new FakeReadClient(new ArrayList<>(responses)), write);
        assertError("GITLAB_ERROR", createService.createIssue("group/project", "title", null, null, "Target"));
        assertError("GITLAB_ERROR", assignService.assignIssueMilestone("group/project", 1, "Target"));
        assertEquals(0, write.createCalls);
        assertEquals(0, write.assignCalls);
    }

    private GitLabWriteService service(FakeReadClient read, FakeWriteClient write) {
        GitLabWriteService service = new GitLabWriteService();
        service.gitLabRestReadClient = read;
        service.gitLabRestWriteClient = write;
        service.tokenProvider = GitLabTokenProvider.service("test-token");
        service.objectMapper = mapper;
        return service;
    }

    private GitLabRestClientBase.RestResponse response(String nextPage, Object body) {
        try {
            return new GitLabRestClientBase.RestResponse(200, nextPage, mapper.writeValueAsString(body));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private void assertSuccess(ToolResponse result) {
        assertFalse(result.isError());
        assertTrue(result.structuredContent() instanceof Map<?, ?>);
    }

    private void assertError(String code, ToolResponse result) {
        assertTrue(result.isError());
        JsonNode payload = mapper.valueToTree(result.structuredContent());
        assertEquals(code, payload.path("code").asText());
    }

    private void assertMilestoneTitle(ToolResponse result, String expected) {
        JsonNode milestone = mapper.valueToTree(result.structuredContent()).path("milestone");
        if (expected == null) {
            assertTrue(milestone.isObject());
            assertEquals(1, milestone.size());
            assertTrue(milestone.path("title").isNull());
        } else {
            assertEquals(expected, milestone.path("title").asText());
        }
    }

    /** Read client with an explicit page sequence. */
    static final class FakeReadClient extends GitLabRestReadClient {
        private final List<GitLabRestClientBase.RestResponse> responses = new ArrayList<>();
        private final List<Integer> pages = new ArrayList<>();

        FakeReadClient(List<GitLabRestClientBase.RestResponse> responses) {
            reset(responses);
        }

        /** Returns the next scripted milestone page or fails on an unexpected call. */
        @Override
        public GitLabRestClientBase.RestResponse listProjectMilestones(String token, String projectFullPath,
                                                                        int items, Integer page) {
            pages.add(page);
            if (responses.isEmpty()) {
                throw new AssertionError("Unexpected milestone page request");
            }
            GitLabRestClientBase.RestResponse response = responses.removeFirst();
            if (page != pages.size()) {
                throw new AssertionError("Unexpected milestone page number: " + page);
            }
            return response;
        }

        /** Replaces the scripted pages before a separate call. */
        void reset(List<GitLabRestClientBase.RestResponse> nextResponses) {
            responses.clear();
            responses.addAll(nextResponses);
            pages.clear();
        }
    }

    /** Write client recording POST and PUT calls. */
    static final class FakeWriteClient extends GitLabRestWriteClient {
        private int createCalls;
        private int assignCalls;
        private Integer createMilestoneId;
        private Integer assignMilestoneId;
        private String responseMilestoneTitle;

        /** Returns a successful issue creation response. */
        @Override
        public GitLabRestClientBase.RestResponse createIssue(String token, String projectFullPath, String title,
                                                              String description, String[] labels, Integer milestoneId) {
            createCalls++;
            createMilestoneId = milestoneId;
            return new GitLabRestClientBase.RestResponse(201, null,
                    issueResponse());
        }

        /** Returns a successful milestone assignment response. */
        @Override
        public GitLabRestClientBase.RestResponse assignIssueMilestone(String token, String projectFullPath,
                                                                       Integer iid, Integer milestoneId) {
            assignCalls++;
            assignMilestoneId = milestoneId;
            return new GitLabRestClientBase.RestResponse(200, null,
                    issueResponse());
        }

        private String issueResponse() {
            String milestone = responseMilestoneTitle == null ? "null"
                    : "{\"title\":\"" + responseMilestoneTitle + "\"}";
            return "{\"iid\":1,\"title\":\"title\",\"updated_at\":\"2026-12-08T00:00:00Z\",\"milestone\":" + milestone + "}";
        }
    }
}