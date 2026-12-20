package io.mcpgitlab.service;

import io.quarkiverse.mcp.server.ToolResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import io.mcpgitlab.client.GitLabRestClientBase;
import io.mcpgitlab.client.GitLabRestReadClient;
import io.mcpgitlab.client.GitLabRestWriteClient;
import io.mcpgitlab.dto.CommitAction;
import io.mcpgitlab.dto.IssueAttachment;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Implements normalized MCP write contracts over GitLab REST v4 (with GraphQL lookups).
 *
 * <p>Creates and updates issues, merge requests, comments, and approvals, and starts,
 * retries, or cancels pipelines and jobs. Shared
 * transport, value normalization, input validation, and the error-handling boundary
 * are inherited from {@link GitLabServiceBase}.
 *
 * <p>Exposed through dedicated MCP tools that are published only when
 * {@code gitlab.write.enabled=true}. Public write behavior and limits are documented in the README.
 */
@ApplicationScoped
public class GitLabWriteService extends GitLabServiceBase {

    @Inject
    GitLabRestWriteClient gitLabRestWriteClient;

    @Inject
    GitLabRestReadClient gitLabRestReadClient;

    /**
     * Creates a new issue in a GitLab project.
     *
     * @param projectFullPath full project path (namespace/project)
     * @param title           issue title
     * @param description     issue description
     * @param labels          array of issue labels; null or an empty array is allowed
     * @param milestoneTitle  milestone title; null or an empty string means no milestone
     * @return normalized MCP response with fields: iid, title, labels, milestone, createdAt, webUrl, references, projectFullPath
     */
    public ToolResponse createIssue(String projectFullPath, String title, String description, String[] labels, String milestoneTitle) {
        return createIssue(projectFullPath, title, description, labels, milestoneTitle, null);
    }

    /** Creates the issue after validating and uploading all supplied files. */
    public ToolResponse createIssue(String projectFullPath, String title, String description, String[] labels,
                                    String milestoneTitle, IssueAttachment[] attachments) {
        return execute(() -> {
            IssueAttachment[] files = IssueAttachmentValidator.validate(attachments);
            if (labels != null && Arrays.stream(labels).anyMatch(label -> label == null || label.isBlank())) {
                throw new GitLabException("VALIDATION_ERROR", "label must not be empty");
            }
            required(title, "title");
            validateProject(projectFullPath);
            Integer milestoneId = optional(milestoneTitle) == null ? null : resolveMilestoneId(projectFullPath, milestoneTitle.trim());

            List<Map<String, Object>> uploaded = files == null ? List.of() : uploadAttachments(projectFullPath, files);
            String text = appendAttachmentLinks(description, uploaded);
            Map<String, Object> issue = createWithUploads("issue", uploaded.size(),
                    () -> gitLabRestWriteClient.createIssue(token(), projectFullPath, title, text, labels, milestoneId));
            Map<String, Object> result = fields(issue, "iid", "title", "labels", "createdAt", "webUrl", "references");
            result.put("milestone", fields(object(issue.get("milestone")), "title"));
            result.put("projectFullPath", projectFullPath);
            if (!uploaded.isEmpty()) {
                result.put("attachments", uploaded);
            }
            return result;
        });
    }

    /**
     * Creates a new issue comment (note) in a GitLab project.
     *
     * @param projectFullPath full project path (namespace/project)
     * @param iid             project-scoped issue IID
     * @param body            comment body
     * @return normalized MCP response with fields: id, noteable_iid, createdAt
     */
    public ToolResponse createIssueNote(String projectFullPath, Integer iid, String body) {
        return createIssueNote(projectFullPath, iid, body, null);
    }

    /** Creates the comment after validating and uploading all supplied files. */
    public ToolResponse createIssueNote(String projectFullPath, Integer iid, String body,
                                        IssueAttachment[] attachments) {
        return execute(() -> {
            IssueAttachment[] files = IssueAttachmentValidator.validate(attachments);
            validateIid(iid);
            required(body, "body");
            validateProject(projectFullPath);

            if (files != null) {
                ensureWriteSuccess(gitLabRestReadClient.getIssue(token(), projectFullPath, iid));
            }
            List<Map<String, Object>> uploaded = files == null ? List.of() : uploadAttachments(projectFullPath, files);
            String text = appendAttachmentLinks(body, uploaded);
            Map<String, Object> note = createWithUploads("comment", uploaded.size(),
                    () -> gitLabRestWriteClient.createIssueNote(token(), projectFullPath, iid, text));
            Map<String, Object> result = fields(note, "id", "noteable_iid", "createdAt");
            result.put("projectFullPath", projectFullPath);
            result.put("iid", iid);
            if (!uploaded.isEmpty()) {
                result.put("attachments", uploaded);
            }
            return result;
        });
    }

    /**
     * Adds or removes issue labels in a GitLab project.
     *
     * @param projectFullPath full project path (namespace/project)
     * @param iid             project-scoped issue IID
     * @param action          action: "add_labels" or "remove_labels"
     * @param labels          comma-separated labels
     * @return normalized MCP response with fields: iid, labels, updatedAt, projectFullPath
     */
    public ToolResponse modifyIssueLabels(String projectFullPath, Integer iid, String action, String labels) {
        return execute(() -> {
            validateIid(iid);
            required(action, "action");
            if (!"add_labels".equals(action) && !"remove_labels".equals(action)) {
                throw new GitLabException("VALIDATION_ERROR", "action must be add_labels or remove_labels");
            }
            required(labels, "labels");
            validateProject(projectFullPath);

            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.modifyIssueLabels(token(), projectFullPath, iid, action, labels);
            ensureWriteSuccess(response);
            Map<String, Object> result = fields(restObject(response), "iid", "labels", "updatedAt");
            result.put("projectFullPath", projectFullPath);
            return result;
        });
    }

    /**
     * Replaces all issue assignees in a GitLab project.
     *
     * @param projectFullPath full project path (namespace/project)
     * @param iid             project-scoped issue IID
     * @param usernames       assignee usernames; null or an empty array removes all assignees
     * @return normalized MCP response with fields: iid, assignees, updatedAt, projectFullPath
     */
    public ToolResponse assignIssue(String projectFullPath, Integer iid, String[] usernames) {
        return execute(() -> {
            validateIid(iid);
            validateProject(projectFullPath);

            List<Integer> assigneeIds = new ArrayList<>();
            if (usernames != null) {
                for (String username : usernames) {
                    if (username == null || username.isBlank()) {
                        throw new GitLabException("VALIDATION_ERROR", "assignee must not be empty");
                    }
                    assigneeIds.add(resolveUserId(username.trim()));
                }
            }

            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.assignIssue(token(), projectFullPath, iid, assigneeIds);
            ensureWriteSuccess(response);
            Map<String, Object> issue = restObject(response);
            Map<String, Object> result = fields(issue, "iid", "updatedAt");
            result.put("assignees", people(issue.get("assignees")));
            result.put("projectFullPath", projectFullPath);
            return result;
        });
    }

    /**
     * Assigns or removes an issue milestone in a GitLab project.
     *
     * @param projectFullPath full project path (namespace/project)
     * @param iid             project-scoped issue IID
     * @param milestoneTitle  milestone title; null or an empty string removes the milestone
     * @return normalized MCP response with fields: iid, milestone, updatedAt, projectFullPath
     */
    public ToolResponse assignIssueMilestone(String projectFullPath, Integer iid, String milestoneTitle) {
        return execute(() -> {
            validateIid(iid);
            validateProject(projectFullPath);
            Integer milestoneId = optional(milestoneTitle) == null ? null : resolveMilestoneId(projectFullPath, milestoneTitle.trim());

            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.assignIssueMilestone(token(), projectFullPath, iid, milestoneId);
            ensureWriteSuccess(response);
            Map<String, Object> issue = restObject(response);
            Map<String, Object> result = fields(issue, "iid", "updatedAt");
            result.put("milestone", fields(object(issue.get("milestone")), "title"));
            result.put("projectFullPath", projectFullPath);
            return result;
        });
    }

    // ******************** Merge requests ********************

    /**
     * Creates a merge request.
     *
     * @return MR write result with assignees/reviewers or an MCP error
     */
    public ToolResponse createMergeRequest(String projectFullPath, String sourceBranch, String targetBranch, String title,
                                           String description, String[] assignees, String[] reviewers, String[] labels,
                                           Boolean removeSourceBranch) {
        return execute(() -> {
            validateProject(projectFullPath);
            required(sourceBranch, "sourceBranch");
            required(targetBranch, "targetBranch");
            required(title, "title");
            validateNonBlank(labels, "label");
            Map<String, Object> body = map();
            body.put("source_branch", sourceBranch);
            body.put("target_branch", targetBranch);
            body.put("title", title);
            putIfPresent(body, "description", optional(description));
            putIfPresent(body, "assignee_ids", resolveUserIds(assignees, "assignee"));
            putIfPresent(body, "reviewer_ids", resolveUserIds(reviewers, "reviewer"));
            putIfPresent(body, "labels", labels == null || labels.length == 0 ? null : String.join(",", labels));
            putIfPresent(body, "remove_source_branch", removeSourceBranch);
            Map<String, Object> mergeRequest = writeObject(gitLabRestWriteClient.createMergeRequest(token(), projectFullPath, body));
            return mergeRequestPeopleResult(mergeRequest, projectFullPath);
        });
    }

    /**
     * Partially updates a merge request: only the supplied fields are sent.
     *
     * @return MR write result with assignees/reviewers or an MCP error
     */
    public ToolResponse updateMergeRequest(String projectFullPath, Integer iid, String title, String description,
                                           String stateEvent, String targetBranch, String[] assignees, String[] reviewers) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(iid);
            if (optional(stateEvent) != null && !"close".equals(stateEvent) && !"reopen".equals(stateEvent)) {
                throw new GitLabException("VALIDATION_ERROR", "stateEvent must be close or reopen");
            }
            Map<String, Object> body = map();
            putIfPresent(body, "title", nonBlankIfPresent(title, "title"));
            putIfPresent(body, "description", description);
            putIfPresent(body, "state_event", optional(stateEvent));
            putIfPresent(body, "target_branch", nonBlankIfPresent(targetBranch, "targetBranch"));
            putIfPresent(body, "assignee_ids", resolveUserIds(assignees, "assignee"));
            putIfPresent(body, "reviewer_ids", resolveUserIds(reviewers, "reviewer"));
            if (body.isEmpty()) {
                throw new GitLabException("VALIDATION_ERROR", "Specify at least one field to change");
            }
            Map<String, Object> mergeRequest = writeObject(gitLabRestWriteClient.updateMergeRequest(token(), projectFullPath, iid, body));
            return mergeRequestPeopleResult(mergeRequest, projectFullPath);
        });
    }

    /**
     * Merges a merge request; {@code sha} protects against merging an unseen HEAD.
     *
     * @return MR write result with mergeCommitSha or an MCP error
     */
    public ToolResponse mergeMergeRequest(String projectFullPath, Integer iid, String mergeCommitMessage,
                                          Boolean removeSourceBranch, String sha) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(iid);
            Map<String, Object> body = map();
            putIfPresent(body, "merge_commit_message", optional(mergeCommitMessage));
            body.put("should_remove_source_branch", Boolean.TRUE.equals(removeSourceBranch));
            putIfPresent(body, "sha", nonBlankIfPresent(sha, "sha"));
            Map<String, Object> mergeRequest = writeObject(gitLabRestWriteClient.mergeMergeRequest(token(), projectFullPath, iid, body));
            Map<String, Object> result = mergeRequestWriteResult(mergeRequest, projectFullPath);
            result.put("mergeCommitSha", value(mergeRequest, "mergeCommitSha"));
            return result;
        });
    }

    /**
     * Approves a merge request on behalf of the service token owner.
     *
     * @return MR write result with approval state or an MCP error
     */
    public ToolResponse approveMergeRequest(String projectFullPath, Integer iid) {
        return approval(projectFullPath, iid, true);
    }

    /**
     * Revokes the service token owner's merge request approval.
     *
     * @return MR write result with approval state or an MCP error
     */
    public ToolResponse unapproveMergeRequest(String projectFullPath, Integer iid) {
        return approval(projectFullPath, iid, false);
    }

    /**
     * Creates a merge request comment.
     *
     * @return normalized note: id, noteable_iid, iid, createdAt, projectFullPath
     */
    public ToolResponse createMergeRequestNote(String projectFullPath, Integer iid, String body) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(iid);
            required(body, "body");
            Map<String, Object> note = writeObject(gitLabRestWriteClient.createMergeRequestNote(token(), projectFullPath, iid, body));
            Map<String, Object> result = fields(note, "id", "noteable_iid", "createdAt");
            result.put("projectFullPath", projectFullPath);
            result.put("iid", iid);
            return result;
        });
    }

    // ******************** CI/CD ********************

    /**
     * Starts a pipeline for a ref with env_var variables.
     *
     * @param variables {key, value} pairs; null means no variables
     * @return pipeline write result or an MCP error
     */
    public ToolResponse createPipeline(String projectFullPath, String ref, List<Map<String, String>> variables) {
        return execute(() -> {
            validateProject(projectFullPath);
            required(ref, "ref");
            Map<String, Object> body = map();
            body.put("ref", ref);
            if (variables != null && !variables.isEmpty()) {
                List<Object> values = new ArrayList<>();
                for (Map<String, String> variable : variables) {
                    String key = variable == null ? null : variable.get("key");
                    if (key == null || key.isBlank()) {
                        throw new GitLabException("VALIDATION_ERROR", "variable key is required");
                    }
                    Map<String, Object> item = map();
                    item.put("key", key);
                    item.put("value", variable.get("value") == null ? "" : variable.get("value"));
                    item.put("variable_type", "env_var");
                    values.add(item);
                }
                body.put("variables", values);
            }
            return pipelineWriteResult(writeObject(gitLabRestWriteClient.createPipeline(token(), projectFullPath, body)), projectFullPath);
        });
    }

    /**
     * Retries failed/canceled pipeline jobs.
     *
     * @return pipeline write result or an MCP error
     */
    public ToolResponse retryPipeline(String projectFullPath, Integer pipelineIid) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(pipelineIid);
            int pipelineId = resolvePipelineId(projectFullPath, pipelineIid);
            return pipelineWriteResult(writeObject(gitLabRestWriteClient.retryPipeline(token(), projectFullPath, pipelineId)), projectFullPath);
        });
    }

    /**
     * Cancels active pipeline jobs.
     *
     * @return pipeline write result or an MCP error
     */
    public ToolResponse cancelPipeline(String projectFullPath, Integer pipelineIid) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(pipelineIid);
            int pipelineId = resolvePipelineId(projectFullPath, pipelineIid);
            return pipelineWriteResult(writeObject(gitLabRestWriteClient.cancelPipeline(token(), projectFullPath, pipelineId)), projectFullPath);
        });
    }

    /**
     * Retries a pipeline job by name; GitLab creates a new attempt with the same name.
     *
     * @return job write result or an MCP error
     */
    public ToolResponse retryJob(String projectFullPath, Integer pipelineIid, String jobName) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(pipelineIid);
            required(jobName, "jobName");
            int jobId = resolveJobId(projectFullPath, pipelineIid, jobName);
            return jobWriteResult(writeObject(gitLabRestWriteClient.retryJob(token(), projectFullPath, jobId)), pipelineIid, projectFullPath);
        });
    }

    // ******************** helpers ********************

    private ToolResponse approval(String projectFullPath, Integer iid, boolean approve) {
        return execute(() -> {
            validateProject(projectFullPath);
            validateIid(iid);
            GitLabRestClientBase.RestResponse response = approve
                    ? gitLabRestWriteClient.approveMergeRequest(token(), projectFullPath, iid)
                    : gitLabRestWriteClient.unapproveMergeRequest(token(), projectFullPath, iid);
            Map<String, Object> approvals = writeObject(response);
            Map<String, Object> mergeRequest = restObject(gitLabRestWriteClient.getMergeRequest(token(), projectFullPath, iid));
            return approvalResult(approvals, mergeRequest, projectFullPath);
        });
    }

    private Map<String, Object> writeObject(GitLabRestClientBase.RestResponse response) {
        ensureWriteSuccess(response);
        return response.body() == null || response.body().isBlank() ? map() : restObject(response);
    }

    private List<Map<String, Object>> uploadAttachments(String projectFullPath, IssueAttachment[] files) {
        List<Map<String, Object>> uploaded = new ArrayList<>();
        int confirmed = 0;
        for (IssueAttachment file : files) {
            String name = file.fileName();
            try {
                byte[] content = Base64.getDecoder().decode(file.contentBase64());
                var response = gitLabRestWriteClient.uploadFile(token(), projectFullPath, name, contentType(name), content);
                int status = response.status();
                if (status == 413) {
                    throw new GitLabException("VALIDATION_ERROR", "File exceeds the GitLab attachment size limit");
                }
                // Never echo upload diagnostics. GitLab may include the file contents.
                if (status == 400 || status == 405 || status == 406 || status == 409 || status == 422) {
                    throw new GitLabException("VALIDATION_ERROR", "GitLab rejected the upload (HTTP " + status + ")");
                }
                ensureRestSuccess(status);
                // Even an unusable response can represent a stored file.
                confirmed++;
                Map<String, Object> data = restObject(response);
                if (data == null || !(data.get("markdown") instanceof String markdown) || markdown.isBlank()) {
                    throw new GitLabException("GITLAB_ERROR", "Invalid response format: expected non-empty markdown");
                }
                uploaded.add(Map.of("fileName", name, "url", markdown));
            } catch (RuntimeException failure) {
                String prefix = "Failed to upload file " + (uploaded.size() + 1) + " (" + name + "): ";
                String suffix = confirmed == 0 ? "" : unlinkedFiles(confirmed);
                if (failure instanceof GitLabException error) {
                    throw new GitLabException(error.code(), prefix + error.getMessage() + suffix, error.details());
                }
                String cause = failure instanceof GitLabRestClientBase.GitLabRestException
                        ? "connection lost during upload. The last upload is unconfirmed" : "invalid upload response";
                throw new GitLabException("GITLAB_ERROR", prefix + cause + suffix);
            }
        }
        return uploaded;
    }

    private String unlinkedFiles(int count) {
        return ". Unlinked files: " + count + ". GitLab 14 does not support deleting uploads via REST.";
    }

    private Map<String, Object> createWithUploads(String entity, int count,
                                                   Supplier<GitLabRestClientBase.RestResponse> create) {
        if (count == 0) {
            var response = create.get();
            ensureWriteSuccess(response);
            return restObject(response);
        }
        String advice = ". The outcome is uncertain. Check the current state before retrying. Uploaded files: " + count;
        GitLabRestClientBase.RestResponse response;
        try {
            response = create.get();
        } catch (GitLabRestClientBase.GitLabRestException failure) {
            throw new GitLabException("GITLAB_ERROR", "Connection lost while creating the " + entity + advice);
        }
        if (response.status() == 502 || response.status() == 504) {
            throw new GitLabException("GITLAB_ERROR", "HTTP " + response.status() + " while creating the " + entity + advice);
        }
        try {
            ensureWriteSuccess(response);
        } catch (GitLabException error) {
            throw new GitLabException(error.code(), error.getMessage() + unlinkedFiles(count), error.details());
        }
        try {
            var result = restObject(response);
            if (result != null && result.get("issue".equals(entity) ? "iid" : "id") != null) {
                return result;
            }
        } catch (GitLabException ignored) {
            // A successful HTTP status does not guarantee a readable creation response.
        }
        throw new GitLabException("GITLAB_ERROR", "Could not parse the " + entity + " response" + advice);
    }

    private String appendAttachmentLinks(String text, List<Map<String, Object>> uploaded) {
        if (uploaded.isEmpty()) {
            return text;
        }
        String links = String.join("\n", uploaded.stream().map(item -> (String) item.get("url")).toList());
        return text == null || text.isEmpty() ? links : text + "\n\n" + links;
    }

    private String contentType(String fileName) {
        String extension = fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        return switch (extension) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "tiff" -> "image/tiff";
            case "ico" -> "image/vnd.microsoft.icon";
            case "webp" -> "image/webp";
            case "mp4", "m4v" -> "video/mp4";
            case "mov" -> "video/quicktime";
            case "webm" -> "video/webm";
            case "ogv" -> "video/ogg";
            case "mp3" -> "audio/mpeg";
            case "oga", "ogg", "spx" -> "audio/ogg";
            case "wav" -> "audio/wav";
            case "pdf" -> "application/pdf";
            case "json" -> "application/json";
            case "xml", "xsd" -> "application/xml";
            default -> "text/plain";
        };
    }

    private int resolvePipelineId(String projectFullPath, int pipelineIid) {
        Map<String, Object> project = graphQL("""
                query PipelineId($fullPath: ID!, $iid: ID) {
                  project(fullPath: $fullPath) { pipeline(iid: $iid) { id } }
                }
                """, vars("fullPath", projectFullPath, "iid", Integer.toString(pipelineIid)), "project");
        Map<String, Object> pipeline = object(project.get("pipeline"));
        if (pipeline.isEmpty()) {
            throw new GitLabException("NOT_FOUND", "Pipeline not found");
        }
        return numericId(pipeline.get("id"));
    }

    private int resolveJobId(String projectFullPath, int pipelineIid, String jobName) {
        Map<String, Object> project = graphQL("""
                query PipelineJobId($fullPath: ID!, $iid: ID, $jobName: String) {
                  project(fullPath: $fullPath) { pipeline(iid: $iid) { job(name: $jobName) { id } } }
                }
                """, vars("fullPath", projectFullPath, "iid", Integer.toString(pipelineIid), "jobName", jobName), "project");
        Map<String, Object> pipeline = object(project.get("pipeline"));
        if (pipeline.isEmpty()) {
            throw new GitLabException("NOT_FOUND", "Pipeline not found");
        }
        Map<String, Object> job = object(pipeline.get("job"));
        if (job.isEmpty()) {
            throw new GitLabException("NOT_FOUND", "Job not found");
        }
        return numericId(job.get("id"));
    }

    /** null means the field is not sent; an empty array sends an empty id list (removes everyone). */
    private List<Integer> resolveUserIds(String[] usernames, String label) {
        if (usernames == null) {
            return null;
        }
        validateNonBlank(usernames, label);
        List<Integer> ids = new ArrayList<>();
        for (String username : usernames) {
            ids.add(resolveUserId(username.trim()));
        }
        return ids;
    }

    private void validateNonBlank(String[] values, String label) {
        if (values != null && Arrays.stream(values).anyMatch(value -> value == null || value.isBlank())) {
            throw new GitLabException("VALIDATION_ERROR", label + " must not be empty");
        }
    }

    /**
     * Optional parameter: {@code null} means not supplied; supplied blank means {@code VALIDATION_ERROR}
     * (otherwise a blank value would silently drop out of the request, e.g. removing the merge {@code sha} guard).
     */
    private String nonBlankIfPresent(String value, String name) {
        if (value != null && value.isBlank()) {
            throw new GitLabException("VALIDATION_ERROR", name + " must not be blank");
        }
        return value;
    }

    private void putIfPresent(Map<String, Object> body, String key, Object value) {
        if (value != null) {
            body.put(key, value);
        }
    }

    Map<String, Object> mergeRequestWriteResult(Map<String, Object> source, String projectFullPath) {
        Map<String, Object> result = fields(source, "iid", "title", "state", "sourceBranch", "targetBranch", "webUrl", "updatedAt");
        result.put("projectFullPath", projectFullPath);
        return result;
    }

    Map<String, Object> mergeRequestPeopleResult(Map<String, Object> source, String projectFullPath) {
        Map<String, Object> result = mergeRequestWriteResult(source, projectFullPath);
        result.put("assignees", people(source.get("assignees")));
        result.put("reviewers", people(source.get("reviewers")));
        return result;
    }

    Map<String, Object> approvalResult(Map<String, Object> approvals, Map<String, Object> mergeRequest, String projectFullPath) {
        Map<String, Object> result = mergeRequestWriteResult(mergeRequest, projectFullPath);
        Object approvalsLeft = value(approvals, "approvalsLeft");
        Object approved = value(approvals, "approved");
        result.put("approved", approved instanceof Boolean flag ? flag
                : approvalsLeft instanceof Number left ? left.intValue() == 0 : null);
        result.put("approvalsLeft", approvalsLeft);
        List<Object> approvedBy = new ArrayList<>();
        for (Map<String, Object> entry : objects(approvals.get("approved_by"))) {
            approvedBy.add(value(object(entry.get("user")), "username"));
        }
        result.put("approvedBy", approvedBy);
        return result;
    }

    Map<String, Object> pipelineWriteResult(Map<String, Object> source, String projectFullPath) {
        Map<String, Object> result = map();
        result.put("pipelineIid", value(source, "iid"));
        result.put("status", lower(value(source, "status")));
        result.put("ref", value(source, "ref"));
        result.put("sha", value(source, "sha"));
        result.put("webUrl", value(source, "webUrl"));
        result.put("projectFullPath", projectFullPath);
        return result;
    }

    Map<String, Object> jobWriteResult(Map<String, Object> source, Integer pipelineIid, String projectFullPath) {
        Map<String, Object> result = map();
        result.put("jobName", value(source, "name"));
        result.put("status", lower(value(source, "status")));
        result.put("pipelineIid", pipelineIid);
        result.put("webUrl", value(source, "webUrl"));
        result.put("projectFullPath", projectFullPath);
        return result;
    }


    /**
     * Resolves a milestone title to a unique numeric id across all pages.
     */
    private Integer resolveMilestoneId(String projectFullPath, String title) {
        Set<Integer> ids = new HashSet<>();
        Set<List<Map<String, Object>>> pageContents = new HashSet<>();
        int page = 1;
        while (true) {
            GitLabRestClientBase.RestResponse response = gitLabRestReadClient.listProjectMilestones(token(), projectFullPath, 100, page);
            List<Map<String, Object>> milestones = restArray(response);
            if (milestones == null) {
                throw new GitLabException("GITLAB_ERROR", "GitLab returned an empty milestone list");
            }
            for (Map<String, Object> milestone : milestones) {
                if (milestone == null) {
                    throw new GitLabException("GITLAB_ERROR", "GitLab returned a malformed milestone");
                }
                if (title.equals(value(milestone, "title"))) {
                    Object rawId = value(milestone, "id");
                    Integer id = null;
                    if (rawId instanceof Integer integer && integer > 0) {
                        id = integer;
                    } else if (rawId instanceof Long longValue && longValue > 0 && longValue <= Integer.MAX_VALUE) {
                        id = longValue.intValue();
                    } else if (rawId instanceof BigInteger bigInteger && bigInteger.signum() > 0
                            && bigInteger.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) <= 0) {
                        id = bigInteger.intValue();
                    }
                    if (id == null) {
                        throw new GitLabException("GITLAB_ERROR", "GitLab returned a malformed milestone id");
                    }
                    ids.add(id);
                }
            }
            if (!milestones.isEmpty() && !pageContents.add(new ArrayList<>(milestones))) {
                throw new GitLabException("GITLAB_ERROR", "GitLab returned repeated milestone page content");
            }
            String next = response.nextPage();
            if (next == null || next.isBlank()) {
                break;
            }
            int nextPage;
            try {
                nextPage = Integer.parseInt(next);
            } catch (NumberFormatException exception) {
                throw new GitLabException("GITLAB_ERROR", "GitLab returned a malformed milestone page number");
            }
            if (nextPage <= page) {
                throw new GitLabException("GITLAB_ERROR", "GitLab returned a repeated milestone page number");
            }
            page = nextPage;
        }
        if (ids.isEmpty()) {
            throw new GitLabException("NOT_FOUND", "Milestone not found: " + title);
        }
        if (ids.size() > 1) {
            throw new GitLabException("VALIDATION_ERROR", "Ambiguous milestone title: " + title);
        }
        return ids.iterator().next();
    }

    /**
     * Resolves a username to a user ID using an exact search.
     */
    private Integer resolveUserId(String username) {
        List<Map<String, Object>> users = restArray(gitLabRestReadClient.getUserByUsername(token(), username));
        if (users.isEmpty()) {
            throw new GitLabException("NOT_FOUND", "User not found: " + username);
        }
        return (Integer) users.getFirst().get("id");
    }

    /**
     * Creates a branch from a branch or commit SHA.
     *
     * @param projectFullPath full project path, including subgroups
     * @param branchName branch name
     * @param ref source branch or commit SHA
     * @return normalized result or an MCP error
     */
    public ToolResponse createBranch(String projectFullPath, String branchName, String ref) {
        return execute(() -> {
            validateProject(projectFullPath);
            required(branchName, "branchName");
            required(ref, "ref");
            GitLabRestClientBase.RestResponse response =
                    gitLabRestWriteClient.createBranch(token(), projectFullPath, branchName, ref);
            ensureWriteStatus(response, 201);
            Map<String, Object> branch = branchDetail(object(restObject(response)));
            if (!branchName.equals(branch.get("name"))
                    || !(object(branch.get("commit")).get("sha") instanceof String sha) || sha.isBlank()) {
                throw new GitLabException("GITLAB_ERROR", "GitLab response does not confirm branch creation");
            }
            return branch;
        });
    }

    /**
     * Deletes one branch by its full name.
     *
     * @param projectFullPath full project path, including subgroups
     * @param branchName branch name
     * @return normalized result or an MCP error
     */
    public ToolResponse deleteBranch(String projectFullPath, String branchName) {
        return execute(() -> {
            validateProject(projectFullPath);
            required(branchName, "branchName");
            GitLabRestClientBase.RestResponse response =
                    gitLabRestWriteClient.deleteBranch(token(), projectFullPath, branchName);
            ensureWriteStatus(response, 204);
            return Map.of("projectFullPath", projectFullPath, "branchName", branchName, "deleted", true);
        });
    }

    /**
     * Creates one commit with ordered file actions in an existing branch.
     *
     * @param projectFullPath full project path, including subgroups
     * @param branch existing target branch
     * @param commitMessage nonblank commit message
     * @param actions ordered file actions
     * @param authorName optional author name
     * @param authorEmail optional author email
     * @return normalized result or an MCP error
     */
    public ToolResponse createCommit(String projectFullPath, String branch, String commitMessage,
                                     CommitAction[] actions, String authorName, String authorEmail) {
        return execute(() -> {
            validateProject(projectFullPath);
            required(branch, "branch");
            required(commitMessage, "commitMessage");
            Map<String, Object> body = map();
            body.put("branch", branch);
            body.put("commit_message", commitMessage);
            body.put("actions", commitActions(actions));
            putIfPresent(body, "author_name", authorName);
            putIfPresent(body, "author_email", authorEmail);

            GitLabRestClientBase.RestResponse target = gitLabRestReadClient.getBranch(token(), projectFullPath, branch);
            ensureWriteStatus(target, 200);
            if (!branch.equals(object(restObject(target)).get("name"))) {
                throw new GitLabException("GITLAB_ERROR", "GitLab response does not confirm the target branch");
            }
            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.createCommit(token(), projectFullPath, body);
            ensureWriteStatus(response, 201);
            Map<String, Object> commit = commitDetail(object(restObject(response)));
            if (!(commit.get("sha") instanceof String sha) || sha.isBlank()) {
                throw new GitLabException("GITLAB_ERROR", "GitLab response does not contain the created commit SHA");
            }
            return commit;
        });
    }

    /**
     * Closes an issue and verifies the returned state.
     *
     * @param projectFullPath full project path, including subgroups
     * @param iid positive project-scoped issue IID
     * @return normalized result or an MCP error
     */
    public ToolResponse closeIssue(String projectFullPath, Integer iid) {
        return execute(() -> {
            validateProject(projectFullPath);
            if (!projectFullPath.matches("[A-Za-z0-9._/-]+")
                    || Arrays.stream(projectFullPath.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."))) {
                throw new GitLabException("VALIDATION_ERROR", "projectFullPath contains invalid path segments");
            }
            validateIid(iid);

            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.closeIssue(token(), projectFullPath, iid);
            ensureWriteSuccess(response);
            Map<String, Object> issue = fields(object(restObject(response)), "iid", "title", "state", "webUrl");
            if (!iid.equals(issue.get("iid")) || !"closed".equals(issue.get("state"))
                    || !(issue.get("title") instanceof String) || !(issue.get("webUrl") instanceof String)) {
                throw new GitLabException("GITLAB_ERROR", "GitLab response does not confirm that the issue is closed");
            }
            issue.put("projectFullPath", projectFullPath);
            return issue;
        });
    }

    /**
     * Reopens an issue and verifies the returned state.
     *
     * @param projectFullPath full project path, including subgroups
     * @param iid positive project-scoped issue IID
     * @return normalized result or an MCP error
     */
    public ToolResponse reopenIssue(String projectFullPath, Integer iid) {
        return execute(() -> {
            validateProject(projectFullPath);
            if (!projectFullPath.matches("[A-Za-z0-9._/-]+")
                    || Arrays.stream(projectFullPath.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."))) {
                throw new GitLabException("VALIDATION_ERROR", "projectFullPath contains invalid path segments");
            }
            validateIid(iid);

            GitLabRestClientBase.RestResponse response = gitLabRestWriteClient.reopenIssue(token(), projectFullPath, iid);
            ensureWriteSuccess(response);
            Map<String, Object> issue = fields(object(restObject(response)), "iid", "title", "state", "webUrl");
            if (!iid.equals(issue.get("iid")) || !"opened".equals(issue.get("state"))
                    || !(issue.get("title") instanceof String) || !(issue.get("webUrl") instanceof String)) {
                throw new GitLabException("GITLAB_ERROR", "GitLab response does not confirm that the issue is opened");
            }
            issue.put("projectFullPath", projectFullPath);
            return issue;
        });
    }

    private List<Map<String, Object>> commitActions(CommitAction[] actions) {
        if (actions == null || actions.length == 0) {
            throw new GitLabException("VALIDATION_ERROR", "Commit file actions are required");
        }
        List<Map<String, Object>> result = new ArrayList<>(actions.length);
        Set<String> paths = new HashSet<>();
        for (CommitAction action : actions) {
            if (action == null || action.action() == null) {
                throw new GitLabException("VALIDATION_ERROR", "Each file action must specify action");
            }
            Map<String, Object> item = map();
            item.put("action", action.action().name());
            item.put("file_path", acceptCommitPath(paths, action.filePath(), "filePath"));
            if (action.action() == CommitAction.Kind.move) {
                item.put("previous_path", acceptCommitPath(paths, action.previousPath(), "previousPath"));
            } else if (action.previousPath() != null) {
                throw new GitLabException("VALIDATION_ERROR", "previousPath is only allowed for move");
            }
            addCommitContent(item, action);
            if (action.lastCommitId() != null) {
                if (action.action() == CommitAction.Kind.create) {
                    throw new GitLabException("VALIDATION_ERROR", "lastCommitId is not allowed for create");
                }
                item.put("last_commit_id", required(action.lastCommitId(), "lastCommitId"));
            }
            result.add(item);
        }
        return result;
    }

    private String acceptCommitPath(Set<String> paths, String path, String field) {
        required(path, field);
        if (path.indexOf(0) >= 0 || path.startsWith("\\") || path.matches("(?s)^[A-Za-z]:[/\\\\].*")
                || Arrays.stream(path.split("/", -1)).anyMatch(
                        segment -> segment.isEmpty() || segment.equals(".") || segment.equals(".."))) {
            throw new GitLabException("VALIDATION_ERROR", field + " must be a path relative to the repository root");
        }
        if (!paths.add(path)) {
            throw new GitLabException("VALIDATION_ERROR", "Multiple actions affect the same path: " + path);
        }
        return path;
    }

    private void addCommitContent(Map<String, Object> item, CommitAction action) {
        String content = action.content();
        CommitAction.Encoding encoding = action.encoding();
        if (content == null) {
            if (action.action() == CommitAction.Kind.create || action.action() == CommitAction.Kind.update) {
                throw new GitLabException("VALIDATION_ERROR", "content is required for create and update");
            }
            if (encoding != null) {
                throw new GitLabException("VALIDATION_ERROR", "encoding requires explicit content");
            }
            return;
        }
        if (action.action() == CommitAction.Kind.delete) {
            throw new GitLabException("VALIDATION_ERROR", "content is not allowed for delete");
        }
        if (encoding == CommitAction.Encoding.base64) {
            try {
                Base64.getDecoder().decode(content);
            } catch (IllegalArgumentException exception) {
                throw new GitLabException("VALIDATION_ERROR", "content must be valid base64");
            }
        }
        item.put("content", content);
        if (encoding != null) {
            item.put("encoding", encoding.name());
        }
    }

    private void ensureWriteStatus(GitLabRestClientBase.RestResponse response, int expectedStatus) {
        ensureWriteSuccess(response);
        if (response.status() != expectedStatus) {
            throw new GitLabException("GITLAB_ERROR", "GitLab returned an unexpected status " + response.status());
        }
    }
}
