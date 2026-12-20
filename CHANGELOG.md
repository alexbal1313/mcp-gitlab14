# Changelog

## 0.6.0

- Attach up to five files when creating an issue or posting an issue comment.
  The optional `attachments` argument accepts file names and base64 content.
  The response includes the corresponding GitLab Markdown links.
- Accept BMP, TIFF, ICO, MP4, M4V, MOV, WebM, OGV, MP3, OGA, OGG, SPX and WAV
  attachments when creating issues and posting issue comments.
- Validate the entire batch before uploading and report partial uploads.
  The decoded limits are 10 MiB per file and 20 MiB per call.
- Raise the default HTTP request body limit to 30 MiB to accommodate base64.
  Calls without attachments retain their existing behavior.

## 0.5.0

- Resolve issue milestones from project **and parent-group** milestones:
  `gitlab_list_project_milestones` requests `include_parent_milestones=true`
  and each item now includes `webUrl`; `gitlab_create_issue` and
  `gitlab_assign_issue_milestone` accept a project or parent-group milestone
  title.
- Milestone title resolution walks all pages, rejects a title matching
  several milestones (`VALIDATION_ERROR`), and guards against malformed ids
  and repeated pagination responses (`GITLAB_ERROR`); previously only the
  first 100 project milestones were scanned.

## 0.4.0

- Add GitLab authentication modes: `GITLAB_AUTH_MODE=service` (default)
  continues to use the service token; `GITLAB_AUTH_MODE=user` runs every
  `tools/call` with the caller's token from the `Authorization: Bearer` header
  of the MCP request.
  The server stays stateless and never stores user tokens.
- Send all GitLab REST and GraphQL calls with `Authorization: Bearer` instead
  of `PRIVATE-TOKEN`.
- Verify the user token with `GET /api/v4/user` before every GraphQL query in
  `user` mode, because GitLab runs GraphQL with an invalid token anonymously.
- Distinguish GitLab HTTP 401 from 403: `CONNECTION_REQUIRED` (`user` mode,
  with `details.reason`) or `AUTH_FAILED` (`service` mode) for 401;
  `ACCESS_DENIED` for 403 in both modes. Log one WARN line per authentication
  refusal without token data.
- Validate the configuration at startup: an invalid mode or `service` mode
  without `TOKEN_GITLAB` stops the server with a clear error.

## 0.3.0

- Add branch creation and deletion tools, including full branch-name URL encoding
  and confirmation of the created branch and commit SHA.
- Add atomic batch commits in existing branches with create, update, delete, and
  move actions, text/base64 content, optional authors, and last-commit guards.
- Add issue closing and reopening with raw argument validation and confirmed
  state results; repeated calls support issues already in the target state.
- Gate all five new tools behind the existing write flag: 54 tools in total
  (34 read and 20 write) when enabled; 34 read tools when disabled.
- Extend service and MCP contract test scenarios, fixtures, and Docker smoke
  expectations; update usage examples and repository write documentation.

## 0.2.1

### Changed

- Upgraded Quarkus to 3.40.1.2.

## 0.2.0

### Breaking

- Write tools are published only when `GITLAB_WRITE_ENABLED=true`
  (`gitlab.write.enabled`, default `false`). Without the flag, the existing
  issue write tools are hidden as well. Set `GITLAB_WRITE_ENABLED=true` in
  `.env` to keep the previous behavior.

### Added

- `GITLAB_WRITE_ENABLED` flag: when `false`, write tools are absent from
  `tools/list` and calls to them are rejected (34 read / 49 total tools).
- Read tools:
  - `gitlab_list_branches`, `gitlab_get_branch`;
  - `gitlab_compare_refs`: commits and changed file paths between two refs;
  - `gitlab_list_project_members`: direct and inherited project members;
  - `gitlab_get_merge_request_commits`;
  - `gitlab_server_info`: GitLab version, connectivity and token check;
  - `gitlab_list_dir`: new `recursive` argument.
- Merge request write tools: `gitlab_create_merge_request`,
  `gitlab_update_merge_request`, `gitlab_merge_merge_request` (with a `sha`
  guard against races), `gitlab_approve_merge_request`,
  `gitlab_unapprove_merge_request`, `gitlab_create_merge_request_note`.
- CI/CD write tools: `gitlab_create_pipeline` (`env_var` variables),
  `gitlab_retry_pipeline`, `gitlab_cancel_pipeline`, `gitlab_retry_job`
  (job selected by `pipelineIid` + `jobName`).

### Changed

- GitLab 405/406 responses from write tools are reported as `VALIDATION_ERROR`.
- `gitlab_merge_merge_request` rejects a blank `sha` instead of merging
  without the HEAD check; `gitlab_update_merge_request` rejects a blank
  `title`/`targetBranch` (an empty `description` still clears it).

## 0.1.0

Initial public release.

- MCP tools for GitLab issues, merge requests, repositories, and CI/CD over Streamable HTTP.
- GraphQL-first GitLab access, complemented by REST v4 where needed.
- Docker Compose deployment.
