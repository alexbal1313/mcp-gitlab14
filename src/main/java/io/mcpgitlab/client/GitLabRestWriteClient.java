package io.mcpgitlab.client;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * REST v4 adapter for GitLab WRITE operations: POST, PUT, and DELETE with a JSON body.
 *
 * <p>Separated from the {@link GitLabRestReadClient} read adapter to isolate the
 * risk of operations that modify GitLab state. Shared HTTP transport, the response type
 * {@link GitLabRestClientBase.RestResponse}, and the transport error
 * {@link GitLabRestClientBase.GitLabRestException} are inherited from
 * {@link GitLabRestClientBase}.
 *
 * <p>Provides issue write endpoints and transport building blocks used by the
 * write service.
 */
@ApplicationScoped
public class GitLabRestWriteClient extends GitLabRestClientBase {

    /**
     * Sends a POST with a JSON body. Returns the unparsed GitLab response so
     * the calling service can normalize the success or error body.
     *
     * @param body       request body to serialize as JSON
     * @param parameters alternating parameter name/value pairs; null values are omitted
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse postJson(String token, String path, Object body, Object... parameters) {
        return post(token, path, body, parameters);
    }

    /**
     * Sends a PUT with a JSON body. Returns the unparsed GitLab response.
     *
     * @param body       request body to serialize as JSON
     * @param parameters alternating parameter name/value pairs; null values are omitted
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse putJson(String token, String path, Object body, Object... parameters) {
        return put(token, path, body, parameters);
    }

    /**
     * Sends a DELETE. Returns the unparsed GitLab response.
     *
     * @param parameters alternating parameter name/value pairs; null values are omitted
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse deletePath(String token, String path, Object... parameters) {
        return delete(token, path, parameters);
    }

    /**
     * Creates a new issue
     *
     * @param token    - GitLab token
     * @param projectFullPath - full project path
     * @param title           - issue title
     * @param description     - issue body
     * @return
     */
    public RestResponse createIssue(String token, String projectFullPath, String title, String description, String[] labels, Integer milestoneId) {
        HashMap<String, Object> body = new HashMap<>();
        body.put("title", title);
        if (description != null && !description.isBlank()) {
            body.put("description", description);
        }
        if (labels != null && labels.length > 0) {
            body.put("labels", String.join(",", Arrays.stream(labels).filter(s -> s != null && !s.isBlank()).toList()));
        }
        if (milestoneId != null) {
            body.put("milestone_id", milestoneId);
        }
        return post(
                token,
                projectPath(projectFullPath) + "/issues",
                body);
    }

    public RestResponse createIssueNote(String token, String projectFullPath, Integer iid, String body) {
        HashMap<String, String> noteBody = new HashMap<>();
        noteBody.put("body", body);
        return post(
                token,
                projectPath(projectFullPath) + "/issues/" + iid + "/notes",
                noteBody);
    }

    /**
     * Adds or removes issue labels.
     *
     * @param token    - GitLab token
     * @param projectFullPath - full project path
     * @param iid             - project-scoped issue IID
     * @param action          - "add_labels" or "remove_labels"
     * @param labels          - comma-separated labels
     * @return GitLab HTTP response
     */
    public RestResponse modifyIssueLabels(String token, String projectFullPath, Integer iid, String action, String labels) {
        HashMap<String, String> body = new HashMap<>();
        body.put(action, labels);
        return put(
                token,
                projectPath(projectFullPath) + "/issues/" + iid,
                body);
    }

    /**
     * Replaces all issue assignees.
     *
     * @param token    - GitLab token
     * @param projectFullPath - full project path
     * @param iid             - project-scoped issue IID
     * @param assigneeIds     - assignee IDs; an empty list removes all assignees
     * @return GitLab HTTP response
     */
    public RestResponse assignIssue(String token, String projectFullPath, Integer iid, List<Integer> assigneeIds) {
        HashMap<String, Object> body = new HashMap<>();
        body.put("assignee_ids", assigneeIds);
        return put(
                token,
                projectPath(projectFullPath) + "/issues/" + iid,
                body);
    }

    /**
     * Assigns or removes an issue milestone.
     *
     * @param token    - GitLab token
     * @param projectFullPath - full project path
     * @param iid             - project-scoped issue IID
     * @param milestoneId     - milestone ID; null removes the milestone
     * @return GitLab HTTP response
     */
    public RestResponse assignIssueMilestone(String token, String projectFullPath, Integer iid, Integer milestoneId) {
        HashMap<String, Object> body = new HashMap<>();
        body.put("milestone_id", milestoneId);
        return put(
                token,
                projectPath(projectFullPath) + "/issues/" + iid,
                body);
    }

    /**
     * Creates a merge request; the service builds the body (only supplied fields).
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse createMergeRequest(String token, String projectFullPath, Map<String, Object> body) {
        return post(token, projectPath(projectFullPath) + "/merge_requests", body);
    }

    /**
     * Partially updates a merge request; the body contains only the fields to change.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse updateMergeRequest(String token, String projectFullPath, int iid, Map<String, Object> body) {
        return put(token, projectPath(projectFullPath) + "/merge_requests/" + iid, body);
    }

    /**
     * Merges a merge request.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse mergeMergeRequest(String token, String projectFullPath, int iid, Map<String, Object> body) {
        return put(token, projectPath(projectFullPath) + "/merge_requests/" + iid + "/merge", body);
    }

    /**
     * Approves a merge request on behalf of the token owner.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse approveMergeRequest(String token, String projectFullPath, int iid) {
        return post(token, projectPath(projectFullPath) + "/merge_requests/" + iid + "/approve", null);
    }

    /**
     * Revokes the token owner's merge request approval.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse unapproveMergeRequest(String token, String projectFullPath, int iid) {
        return post(token, projectPath(projectFullPath) + "/merge_requests/" + iid + "/unapprove", null);
    }

    /**
     * Creates a merge request comment.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse createMergeRequestNote(String token, String projectFullPath, int iid, String body) {
        return post(token, projectPath(projectFullPath) + "/merge_requests/" + iid + "/notes", Map.of("body", body));
    }

    /**
     * Starts a pipeline for a ref.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse createPipeline(String token, String projectFullPath, Map<String, Object> body) {
        return post(token, projectPath(projectFullPath) + "/pipeline", body);
    }

    /**
     * Retries failed/canceled pipeline jobs by numeric pipeline id.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse retryPipeline(String token, String projectFullPath, int pipelineId) {
        return post(token, projectPath(projectFullPath) + "/pipelines/" + pipelineId + "/retry", null);
    }

    /**
     * Cancels active pipeline jobs by numeric pipeline id.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse cancelPipeline(String token, String projectFullPath, int pipelineId) {
        return post(token, projectPath(projectFullPath) + "/pipelines/" + pipelineId + "/cancel", null);
    }

    /**
     * Retries a job by numeric id.
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse retryJob(String token, String projectFullPath, int jobId) {
        return post(token, projectPath(projectFullPath) + "/jobs/" + jobId + "/retry", null);
    }

    /**
     * Returns a merge request (used to enrich approve/unapprove responses).
     *
     * @return GitLab HTTP response without logging unfiltered data
     */
    public RestResponse getMergeRequest(String token, String projectFullPath, int iid) {
        return get(token, projectPath(projectFullPath) + "/merge_requests/" + iid);
    }

    /**
     * Creates a branch from a branch or commit SHA.
     *
     * @param token GitLab access token
     * @param projectFullPath full project path, including subgroups
     * @param branchName branch name
     * @param ref source branch or commit SHA
     * @return GitLab HTTP response
     */
    public RestResponse createBranch(String token, String projectFullPath, String branchName, String ref) {
        return post(token, projectPath(projectFullPath) + "/repository/branches", null,
                "branch", branchName, "ref", ref);
    }

    /**
     * Deletes one branch by its full name.
     *
     * @param token GitLab access token
     * @param projectFullPath full project path, including subgroups
     * @param branchName branch name
     * @return GitLab HTTP response
     */
    public RestResponse deleteBranch(String token, String projectFullPath, String branchName) {
        return delete(token, projectPath(projectFullPath) + "/repository/branches/" + encode(branchName));
    }

    /**
     * Creates one commit with ordered file actions in an existing branch.
     *
     * @param token GitLab access token
     * @param projectFullPath full project path, including subgroups
     * @param body commit request body
     * @return GitLab HTTP response
     */
    public RestResponse createCommit(String token, String projectFullPath, Map<String, Object> body) {
        return post(token, projectPath(projectFullPath) + "/repository/commits", body);
    }

    /**
     * Closes an issue and verifies the returned state.
     *
     * @param token GitLab access token
     * @param projectFullPath full project path, including subgroups
     * @param iid positive project-scoped issue IID
     * @return GitLab HTTP response
     */
    public RestResponse closeIssue(String token, String projectFullPath, Integer iid) {
        return put(token, projectPath(projectFullPath) + "/issues/" + iid, Map.of("state_event", "close"));
    }

    /**
     * Reopens an issue and verifies the returned state.
     *
     * @param token GitLab access token
     * @param projectFullPath full project path, including subgroups
     * @param iid positive project-scoped issue IID
     * @return GitLab HTTP response
     */
    public RestResponse reopenIssue(String token, String projectFullPath, Integer iid) {
        return put(token, projectPath(projectFullPath) + "/issues/" + iid, Map.of("state_event", "reopen"));
    }

    /** Uploads a validated file to the project using the caller's token. */
    public RestResponse uploadFile(String token, String projectFullPath, String fileName,
                                   String contentType, byte[] content) {
        return postMultipart(token, projectPath(projectFullPath) + "/uploads", fileName, contentType, content);
    }
}
