package io.mcpgitlab.client;

import jakarta.enterprise.inject.Vetoed;

import java.net.http.HttpTimeoutException;
import java.util.Map;

/** REST client stub for a timeout after attempting to send a commit. */
@Vetoed
public final class CommitTimeoutClient extends GitLabRestWriteClient {

    private int attempts;

    /**
     * Simulates a transport error while creating a commit.
     *
     * @param privateToken GitLab access token
     * @param projectFullPath full project path
     * @param body request body
     * @return REST response
     */
    @Override
    public RestResponse createCommit(String privateToken, String projectFullPath, Map<String, Object> body) {
        attempts++;
        throw new GitLabRestException("Unable to reach GitLab", new HttpTimeoutException("Request timed out"));
    }

    /**
     * Returns the number of commit submission attempts.
     *
     * @return number of write client calls
     */
    public int attempts() {
        return attempts;
    }
}
