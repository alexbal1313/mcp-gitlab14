package io.mcpgitlab.client;

import jakarta.enterprise.inject.Vetoed;

import java.net.http.HttpTimeoutException;

@Vetoed
public final class AttachmentTransportClient extends GitLabRestWriteClient {

    private volatile boolean failCreate;
    private volatile String failUploadName;

    /** Creates a client connected to the local stub. */
    public AttachmentTransportClient(String endpoint) {
        baseUri = endpoint;
    }

    /** Simulates a timeout during issue creation when enabled. */
    @Override
    public RestResponse createIssue(String token, String projectFullPath, String title,
                                    String description, String[] labels, Integer milestoneId) {
        if (failCreate) {
            throw new GitLabRestException("Could not connect to GitLab", new HttpTimeoutException("connection lost"));
        }
        return super.createIssue(token, projectFullPath, title, description, labels, milestoneId);
    }

    /** Simulates an upload timeout for the selected file. */
    @Override
    public RestResponse uploadFile(String token, String projectFullPath, String fileName,
                                   String contentType, byte[] content) {
        if (fileName.equals(failUploadName)) {
            throw new GitLabRestException("Could not connect to GitLab", new HttpTimeoutException("connection lost"));
        }
        return super.uploadFile(token, projectFullPath, fileName, contentType, content);
    }

    /** Controls timeouts during issue creation. */
    public void setFailCreate(boolean failCreate) {
        this.failCreate = failCreate;
    }

    /** Selects the file whose upload should time out. */
    public void setFailUploadName(String failUploadName) {
        this.failUploadName = failUploadName;
    }
}
