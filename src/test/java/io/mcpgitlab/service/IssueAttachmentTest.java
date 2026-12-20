package io.mcpgitlab.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.quarkiverse.mcp.server.ToolResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.mcpgitlab.client.AttachmentTransportClient;
import io.mcpgitlab.client.GitLabRestReadClient;
import io.mcpgitlab.client.GitLabRestWriteClient;
import io.mcpgitlab.dto.IssueAttachment;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IssueAttachmentTest {

    private static final String PROJECT = "group/subgroup/project";
    private static final int IID = 7;
    private static final String PROJECT_PATH = "/api/v4/projects/group%2Fsubgroup%2Fproject/";
    private static final String UPLOADS_PATH = PROJECT_PATH + "uploads";
    private static final String ISSUE_PATH = PROJECT_PATH + "issues";
    private static final String NOTE_PATH = PROJECT_PATH + "issues/7/notes";
    private static final byte[] PNG_HEADER = {
            (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final byte[] JPEG_HEADER = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF_HEADER = "GIF89a".getBytes(StandardCharsets.UTF_8);
    private static final byte[] WEBP_HEADER = "RIFF\u0000\u0000\u0000\u0000WEBP".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PDF_HEADER = "%PDF-1.4".getBytes(StandardCharsets.UTF_8);
    private static final String TOKEN = "test-token";

    private final ObjectMapper json = new ObjectMapper();
    private final GitLabWriteService service = new GitLabWriteService();
    private final Queue<Request> requests = new ConcurrentLinkedQueue<>();
    private volatile Response issueResponse = new Response(201, ISSUE_JSON);
    private volatile Response noteResponse = new Response(201, NOTE_JSON);
    private volatile Response uploadResponse = new Response(201, UPLOAD_JSON);
    private volatile int failUploadAt = -1;
    private volatile Response overrideUpload;
    private volatile Response milestoneResponse = new Response(200, "[]");
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        service.objectMapper = json;
        service.tokenProvider = GitLabTokenProvider.service(TOKEN);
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
    void createIssueWithoutAttachmentsKeepsLegacyPath() throws IOException {
        ToolResponse legacy = service.createIssue(PROJECT, "Title", "Body", null, null);
        ToolResponse withNull = service.createIssue(PROJECT, "Title", "Body", null, null, null);
        ToolResponse withEmpty = service.createIssue(PROJECT, "Title", "Body", null, null, new IssueAttachment[0]);
        assertTransport("POST", "POST", "POST");
        for (Request request : requests) {
            assertEquals(ISSUE_PATH, request.path());
            assertEquals("Body", json.readTree(request.raw()).path("description").asText());
        }
        for (ToolResponse response : List.of(legacy, withNull, withEmpty)) {
            assertFalse(response.isError());
            assertFalse(json.valueToTree(response.structuredContent()).has("attachments"));
        }
    }

    @Test
    void createIssueNoteWithoutAttachmentsKeepsLegacyPath() {
        ToolResponse legacy = service.createIssueNote(PROJECT, IID, "Body", null);
        ToolResponse withEmpty = service.createIssueNote(PROJECT, IID, "Body", new IssueAttachment[0]);
        assertTransport("POST", "POST");
        assertEquals(NOTE_PATH, requests.element().path());
        for (ToolResponse response : List.of(legacy, withEmpty)) {
            assertFalse(response.isError());
            assertFalse(json.valueToTree(response.structuredContent()).has("attachments"));
        }
    }

    @Test
    void uploadsFiveFilesInOrderWithExactBytesAndLinks() throws IOException {
        List<IssueAttachment> attachments = List.of(
                attachment("one.png", PNG_HEADER, "first"),
                attachment("two.jpg", JPEG_HEADER, "second"),
                attachment("three.gif", GIF_HEADER, "third"),
                attachment("four.webp", WEBP_HEADER, "fourth"),
                attachment("five.pdf", PDF_HEADER, "fifth"));
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                attachments.toArray(new IssueAttachment[0]));

        assertFalse(response.isError());
        assertTransport("POST", "POST", "POST", "POST", "POST", "POST");
        List<Request> uploadRequests = requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).toList();
        assertEquals(5, uploadRequests.size());
        for (int index = 0; index < 5; index++) {
            Request upload = uploadRequests.get(index);
            IssueAttachment attachment = attachments.get(index);
            String boundary = upload.contentType().substring("multipart/form-data; boundary=".length());
            assertTrue(upload.contentType().startsWith("multipart/form-data; boundary="));
            assertTrue(upload.rawBody().startsWith("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\""));
            assertTrue(upload.rawBody().endsWith("\r\n--" + boundary + "--\r\n"));
            String mime = List.of("image/png", "image/jpeg", "image/gif", "image/webp", "application/pdf").get(index);
            assertTrue(upload.rawBody().contains("\r\nContent-Type: " + mime + "\r\n\r\n"));
            byte[] expected = Base64.getDecoder().decode(attachment.contentBase64());
            byte[] actual = upload.raw();
            int filenameEnd = new String(actual, StandardCharsets.ISO_8859_1).indexOf("filename=\"");
            int start = indexOfCrlfCrlf(actual, filenameEnd);
            int end = lastIndexOfCrlfDash(actual);
            assertArrayEquals(expected, java.util.Arrays.copyOfRange(actual, start, end),
                    "file bytes for " + attachment.fileName());
            assertTrue(upload.authorization().startsWith("Bearer " + TOKEN));
        }
        JsonNode result = json.valueToTree(response.structuredContent());
        assertEquals(5, result.path("attachments").size());
        for (int index = 0; index < 5; index++) {
            assertEquals(attachments.get(index).fileName(),
                    result.path("attachments").get(index).path("fileName").asText());
            assertEquals("![" + attachments.get(index).fileName() + "](https://gitlab.example/uploads/"
                    + attachments.get(index).fileName() + ")",
                    result.path("attachments").get(index).path("url").asText());
        }
        JsonNode issueBody = json.readTree(lastRequest("POST").raw());
        String description = issueBody.path("description").asText();
        assertTrue(description.startsWith("Body\n\n"), description);
        for (int index = 4; index >= 0; index--) {
            String link = "![" + attachments.get(index).fileName() + "](https://gitlab.example/uploads/"
                    + attachments.get(index).fileName() + ")";
            assertTrue(description.endsWith(link), description);
            description = description.substring(0, description.lastIndexOf('\n'));
        }
    }

    @Test
    void uploadsSingleFileWithEmptyDescriptionLeavesOnlyLinks() throws IOException {
        ToolResponse response = service.createIssue(PROJECT, "Title", "", null, null,
                new IssueAttachment[]{attachment("only.png", PNG_HEADER, "content")});
        assertFalse(response.isError());
        JsonNode issueBody = json.readTree(lastRequest("POST").raw());
        assertEquals("![only.png](https://gitlab.example/uploads/only.png)", issueBody.path("description").asText());
        assertEquals(1, json.valueToTree(response.structuredContent()).path("attachments").size());
    }

    @Test
    void noteWithAttachmentAppendsLinkToBody() throws IOException {
        assertFalse(service.createIssueNote(PROJECT, IID, "Comment",
                new IssueAttachment[]{attachment("note.png", PNG_HEADER, "picture")}).isError());
        assertTransport("GET", "POST", "POST");
        JsonNode noteBody = json.readTree(lastRequest("POST").raw());
        assertEquals("Comment\n\n![note.png](https://gitlab.example/uploads/note.png)", noteBody.path("body").asText());
    }

    @Test
    void rejectsDangerousFileNames() {
        for (String name : List.of("path/file.png", "back\\slash.png", "line\nbreak.png",
                "quote\"name.png", ".hidden", "..", "a".repeat(252) + ".png",
                "control\u0085.png", "bell\u0007.png")) {
            assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment(name, PNG_HEADER, "content")}));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void extensionComparisonIsLocaleIndependent() {
        java.util.Locale original = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment("THREE.GIF", GIF_HEADER, "gif")}).isError());
            assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment("REPORT.PNG", PNG_HEADER, "png")}).isError());
        } finally {
            java.util.Locale.setDefault(original);
        }
    }

    @Test
    void acceptsUnicodeFileNameAndRejectsQuote() {
        assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("résumé.png", PNG_HEADER, "résumé")}).isError());
        Request upload = requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).findFirst().orElseThrow();
        assertTrue(upload.rawBody().contains("filename=\"résumé.png\""), upload.rawBody());

        requests.clear();
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("quote\".png", PNG_HEADER, "quote")}));
    }

    @Test
    void checksGitLabMediaHeadersAndMultipartTypes() {
        record Media(String extension, String header, String mime) {}
        for (Media media : List.of(
                new Media("BMP", "424d", "image/bmp"),
                new Media("tiff", "49492a00", "image/tiff"),
                new Media("tiff", "4d4d002a", "image/tiff"),
                new Media("ico", "000001000100", "image/vnd.microsoft.icon"),
                new Media("mp4", "000000146674797069736f6d", "video/mp4"),
                new Media("m4v", "00000014667479704d345620", "video/mp4"),
                new Media("mov", "000000086d6f6f76", "video/quicktime"),
                new Media("webm", "1a45dfa3", "video/webm"),
                new Media("ogv", "4f67675300", "video/ogg"),
                new Media("mp3", "49443304", "audio/mpeg"),
                new Media("mp3", "fffb9064", "audio/mpeg"),
                new Media("oga", "4f67675300", "audio/ogg"),
                new Media("ogg", "4f67675300", "audio/ogg"),
                new Media("spx", "4f67675300", "audio/ogg"),
                new Media("wav", "524946460000000057415645", "audio/wav"))) {
            requests.clear();
            String name = "sample." + media.extension();
            assertValidationErrorWithoutRequests(service.createIssueNote(PROJECT, IID, "Comment",
                    new IssueAttachment[]{attachment(name, PNG_HEADER, "wrong format")}));
            byte[] header = java.util.HexFormat.of().parseHex(media.header());
            assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment(name, header, "data")}).isError(), name);
            assertTransport("POST", "POST");
            assertEquals(UPLOADS_PATH, requests.element().path());
            assertTrue(requests.element().rawBody().contains("\r\nContent-Type: " + media.mime() + "\r\n\r\n"), name);
        }
    }

    @Test
    void rejectsUnsupportedTypesAndFormatsBeforeAnyRequest() {
        for (IssueAttachment attachment : List.of(
                attachment("evil.svg", PNG_HEADER, "<svg/>"),
                attachment("page.html", PNG_HEADER, "<html/>"),
                attachment("app.exe", PNG_HEADER, "MZ"),
                new IssueAttachment("doc.txt", "invalid-base64!!!"),
                new IssueAttachment("doc.txt", "data:text/plain,hello"),
                new IssueAttachment("doc.txt", "file:abc123"),
                new IssueAttachment("doc.txt", ""),
                new IssueAttachment(null, "AAE="),
                new IssueAttachment("doc.txt", null))) {
            assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment}));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void checksEveryTextExtensionAndRejectsNullBytes() {
        for (String extension : List.of("txt", "md", "markdown", "csv", "json", "xml", "xsd")) {
            String name = "report." + extension;
            var valid = new IssueAttachment[]{new IssueAttachment(name, "YQ==")};
            assertArrayEquals(valid, IssueAttachmentValidator.validate(valid));
            assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", null, null, null,
                    new IssueAttachment[]{new IssueAttachment(name, "YQA=")}));
        }
    }

    @Test
    void blankCommentAndWrappedBase64FailBeforeIssueLookup() {
        assertValidationErrorWithoutRequests(service.createIssueNote(PROJECT, IID, "  ",
                new IssueAttachment[]{new IssueAttachment("report.txt", "YQ==")}));
        assertValidationErrorWithoutRequests(service.createIssueNote(PROJECT, IID, "Comment",
                new IssueAttachment[]{new IssueAttachment("report.txt", "YQ==\n")}));
    }

    @Test
    void blankMarkdownStopsCreationAndCountsTheUpload() {
        overrideUpload = new Response(201, "{\"markdown\":\"   \"}");
        JsonNode error = assertError("GITLAB_ERROR", service.createIssueNote(PROJECT, IID, "Comment",
                new IssueAttachment[]{new IssueAttachment("report.txt", "YQ==")}));
        assertTrue(error.path("message").asText().contains("Unlinked files: 1"));
        assertTransport("GET", "POST");
        assertEquals(UPLOADS_PATH, lastRequest("POST").path());
    }

    @Test
    void acceptsExactFileAndAggregateLimits() {
        byte[] bytes = new byte[10 * 1024 * 1024];
        System.arraycopy(PNG_HEADER, 0, bytes, 0, PNG_HEADER.length);
        var file = new IssueAttachment("a".repeat(251) + ".png", Base64.getEncoder().encodeToString(bytes));
        var pair = new IssueAttachment[]{file, file};
        assertArrayEquals(pair, IssueAttachmentValidator.validate(pair));
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", null, null, null,
                new IssueAttachment[]{file, file, new IssueAttachment("extra.txt", "YQ==")}));
    }

    @Test
    void rejectsTooManyFilesAndOversize() {
        List<IssueAttachment> six = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            six.add(attachment("file" + index + ".png", PNG_HEADER, "data"));
        }
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                six.toArray(new IssueAttachment[0])));
        assertTrue(requests.isEmpty());

        byte[] huge = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy(PNG_HEADER, 0, huge, 0, PNG_HEADER.length);
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{new IssueAttachment("huge.png", Base64.getEncoder().encodeToString(huge))}));
        assertTrue(requests.isEmpty());

        byte[] part = new byte[5 * 1024 * 1024];
        System.arraycopy(PNG_HEADER, 0, part, 0, PNG_HEADER.length);
        List<IssueAttachment> five = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            five.add(new IssueAttachment("part" + index + ".png", Base64.getEncoder().encodeToString(part)));
        }
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                five.toArray(new IssueAttachment[0])));
        assertTrue(requests.isEmpty());
    }

    @Test
    void rejectsEmptyFileAndWrongContentForExtension() {
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{new IssueAttachment("empty.png",
                        Base64.getEncoder().encodeToString(new byte[0]))}));
        assertValidationErrorWithoutRequests(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("fake.png", "invalid png content".getBytes(StandardCharsets.UTF_8), "")}));
        assertTrue(requests.isEmpty());
    }

    @Test
    void noteOnMissingIssueUploadsNothing() {
        issueResponse = new Response(404, "{\"message\":\"404 Not found\"}");
        assertError("NOT_FOUND", service.createIssueNote(PROJECT, IID, "Body",
                new IssueAttachment[]{attachment("x.png", PNG_HEADER, "data")}));
        assertTrue(requests.stream().noneMatch(request -> UPLOADS_PATH.equals(request.path())));
        assertTransport("GET");
    }

    @Test
    void createIssueWithMissingMilestoneUploadsNothing() {
        milestoneResponse = new Response(404, "{}");
        assertError("NOT_FOUND", service.createIssue(PROJECT, "Title", "Body", null, "missing",
                new IssueAttachment[]{attachment("x.png", PNG_HEADER, "data")}));
        assertTrue(requests.stream().noneMatch(request -> UPLOADS_PATH.equals(request.path())));
    }

    @Test
    void stopsAfterSecondUploadFailureAndCountsOrphans() {
        failUploadAt = 2;
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one"),
                        attachment("two.png", PNG_HEADER, "two"),
                        attachment("three.png", PNG_HEADER, "three")}));
        assertTrue(error.path("message").asText().contains("two.png"), error.path("message").asText());
        assertTrue(error.path("message").asText().contains("Unlinked files: 1"),
                error.path("message").asText());
        assertEquals(2, requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).count());
        assertTrue(requests.stream().allMatch(request -> UPLOADS_PATH.equals(request.path())));
    }

    @Test
    void rejectsUploadResponseWithoutMarkdown() {
        overrideUpload = new Response(201, "{\"url\":\"/uploads/x/one.png\"}");
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertTrue(requests.stream().noneMatch(request -> ISSUE_PATH.equals(request.path())));
        assertTrue(error.path("message").asText().contains("Unlinked files: 1"),
                error.path("message").asText());
    }

    @Test
    void uploadResponseWithNonStringMarkdownIsFormatErrorNotTransport() {
        overrideUpload = new Response(201, "{\"markdown\":{\"text\":\"x\"}}");
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertTrue(error.path("message").asText().contains("Invalid response format"), error.path("message").asText());
        assertFalse(error.path("message").asText().contains("connection lost"), error.path("message").asText());
    }

    @Test
    void mapsUploadHttpErrors() {
        overrideUpload = new Response(413, "Bad Request");
        JsonNode tooLarge = assertError("VALIDATION_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertTrue(tooLarge.path("message").asText().contains("limit"), tooLarge.path("message").asText());

        overrideUpload = new Response(401, "{}");
        assertError("AUTH_FAILED", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));

        overrideUpload = new Response(403, "{}");
        assertError("ACCESS_DENIED", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));

        overrideUpload = new Response(404, "{}");
        assertError("NOT_FOUND", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));

        for (int status : new int[]{400, 405, 406, 409, 422}) {
            overrideUpload = new Response(status, "{\"message\":\"SECRET_IN_SERVER_DIAGNOSTICS\"}");
            JsonNode rejected = assertError("VALIDATION_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
            assertFalse(rejected.path("message").asText().contains("SECRET_IN_SERVER_DIAGNOSTICS"),
                    rejected.path("message").asText());
        }
    }

    @Test
    void issueCreateFailureAfterUploadNamesOrphanCount() {
        issueResponse = new Response(500, "{\"message\":\"boom\"}");
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("boom"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Unlinked files: 1"),
                payload.path("message").asText());
    }

    @Test
    void noteCreateFailureAfterUploadNamesOrphanCount() {
        noteResponse = new Response(500, "{\"message\":\"boom\"}");
        ToolResponse response = service.createIssueNote(PROJECT, IID, "Body",
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertTrue(payload.path("message").asText().contains("Unlinked files: 1"),
                payload.path("message").asText());
    }

    @Test
    void transportFailureAtIssueCreateNamesOrphansAndUncertainty() {
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        AttachmentTransportClient client = new AttachmentTransportClient(endpoint);
        client.setFailCreate(true);
        service.gitLabRestWriteClient = client;
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("uncertain"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Uploaded files: 1"),
                payload.path("message").asText());
        assertFalse(payload.path("message").asText().contains("Unlinked files"), payload.path("message").asText());
    }

    @Test
    void transportFailureDuringUploadNamesOrphansAndUncertainty() {
        failUploadAt = 2;
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        AttachmentTransportClient client = new AttachmentTransportClient(endpoint);
        client.setFailUploadName("two.png");
        service.gitLabRestWriteClient = client;
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one"),
                        attachment("two.png", PNG_HEADER, "two")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("two.png"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("connection lost"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Unlinked files: 1"),
                payload.path("message").asText());
    }

    @Test
    void parseFailureOfSuccessfulCreateAfterUploadRecommendsReadCheck() {
        issueResponse = new Response(201, "not-json");
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("Could not parse"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Check the current state"), payload.path("message").asText());
        assertFalse(payload.path("message").asText().contains("Unlinked files"), payload.path("message").asText());
    }

    @Test
    void nullBodyOfSuccessfulCreateAfterUploadKeepsContext() {
        issueResponse = new Response(201, "null");
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("Could not parse"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Uploaded files: 1"), payload.path("message").asText());
    }

    @Test
    void gatewayTimeoutAfterUploadKeepsUncertainty() {
        issueResponse = new Response(504, "Gateway Timeout");
        ToolResponse response = service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")});
        assertTrue(response.isError());
        JsonNode payload = json.valueToTree(response.structuredContent());
        assertEquals("GITLAB_ERROR", payload.path("code").asText());
        assertTrue(payload.path("message").asText().contains("504"), payload.path("message").asText());
        assertTrue(payload.path("message").asText().contains("Check the current state"), payload.path("message").asText());
        assertFalse(payload.path("message").asText().contains("Unlinked files"), payload.path("message").asText());
    }

    @Test
    void firstUploadFailureNamesFileWithSafeDescription() {
        failUploadAt = 1;
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertTrue(error.path("message").asText().contains("one.png"), error.path("message").asText());
        assertTrue(error.path("message").asText().contains("GitLab returned error 500"), error.path("message").asText());
        assertFalse(error.path("message").asText().contains("upload failed"), error.path("message").asText());
    }

    @Test
    void uploadServerErrorBodyDoesNotLeakContent() {
        String secret = "SECRET_IN_SERVER_DIAGNOSTICS";
        failUploadAt = 1;
        overrideUpload = new Response(500, "{\"message\":\"rejected content: " + secret + "\"}");
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertFalse(error.path("message").asText().contains(secret), error.path("message").asText());
        assertFalse(error.path("message").asText().contains("rejected content"), error.path("message").asText());
    }

    @Test
    void uploadNullBodyIsFormatErrorNotTransport() {
        overrideUpload = new Response(201, "null");
        JsonNode error = assertError("GITLAB_ERROR", service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}));
        assertTrue(error.path("message").asText().contains("response format"), error.path("message").asText());
        assertFalse(error.path("message").asText().contains("connection lost"), error.path("message").asText());
    }

    @Test
    void contentNeverLeaksToResultErrorsOrLogs() {
        String secret = "SECRET_CONTENT_MARKER";
        IssueAttachment leaky = attachment("secret.png", PNG_HEADER, secret);
        String encoded = leaky.contentBase64();
        assertFalse(encoded.isEmpty());

        List<String> logLines = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            /** Collects messages for the disclosure check. */
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logLines.add(new java.util.logging.SimpleFormatter().formatMessage(record));
            }

            /** Keeps captured messages in memory. */
            @Override
            public void flush() {
            }

            /** Requires no external cleanup. */
            @Override
            public void close() {
            }
        };
        org.jboss.logmanager.Logger rootLogger = org.jboss.logmanager.Logger.getLogger("");
        rootLogger.addHandler(handler);
        try {
            ToolResponse success = service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{leaky});
            assertFalse(success.isError());
            assertNoContent(json.valueToTree(success.structuredContent()).toString(), secret, encoded);

            issueResponse = new Response(500, "{\"message\":\"boom\"}");
            ToolResponse failure = service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{leaky});
            assertNoContent(json.valueToTree(failure.structuredContent()).toString(), secret, encoded);

            failUploadAt = 1;
            overrideUpload = new Response(500, "{\"message\":\"boom\"}");
            ToolResponse uploadFailure = service.createIssue(PROJECT, "Title", "Body", null, null,
                    new IssueAttachment[]{leaky});
            assertNoContent(json.valueToTree(uploadFailure.structuredContent()).toString(), secret, encoded);
        } finally {
            rootLogger.removeHandler(handler);
        }
        for (String line : logLines) {
            assertFalse(line.contains(secret), line);
            assertFalse(line.contains(encoded), line);
        }
    }

    private static void assertNoContent(String text, String secret, String encoded) {
        assertFalse(text.contains(secret), text);
        assertFalse(text.contains(encoded), text);
    }

    @Test
    void uploadUsesCurrentModeToken() {
        assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}).isError());
        Request upload = requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).findFirst().orElseThrow();
        assertEquals("Bearer " + TOKEN, upload.authorization());
    }

    @Test
    void uploadAndIssueCreateUseSameUserToken() {
        service.tokenProvider = GitLabTokenProvider.user(() -> "Bearer user-token-header");
        assertFalse(service.createIssue(PROJECT, "Title", "Body", null, null,
                new IssueAttachment[]{attachment("one.png", PNG_HEADER, "one")}).isError());
        Request upload = requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).findFirst().orElseThrow();
        Request issue = requests.stream().filter(request -> ISSUE_PATH.equals(request.path())).findFirst().orElseThrow();
        assertEquals("Bearer user-token-header", upload.authorization());
        assertEquals(upload.authorization(), issue.authorization());
    }

    private Request lastRequest(String method) {
        List<Request> matching = requests.stream().filter(request -> method.equals(request.method())).toList();
        return matching.getLast();
    }

    private IssueAttachment attachment(String name, byte[] header, String content) {
        return attachment(name, header, content.getBytes(StandardCharsets.UTF_8));
    }

    private IssueAttachment attachment(String name, byte[] header, byte[] content) {
        byte[] bytes = new byte[header.length + content.length];
        System.arraycopy(header, 0, bytes, 0, header.length);
        System.arraycopy(content, 0, bytes, header.length, content.length);
        return new IssueAttachment(name, Base64.getEncoder().encodeToString(bytes));
    }

    private static int indexOfCrlfCrlf(byte[] bytes, int from) {
        for (int index = Math.max(from, 0); index + 3 < bytes.length; index++) {
            if (bytes[index] == '\r' && bytes[index + 1] == '\n' && bytes[index + 2] == '\r' && bytes[index + 3] == '\n') {
                return index + 4;
            }
        }
        return -1;
    }

    private static int lastIndexOfCrlfDash(byte[] bytes) {
        for (int index = bytes.length - 4; index >= 0; index--) {
            if (bytes[index] == '\r' && bytes[index + 1] == '\n' && bytes[index + 2] == '-' && bytes[index + 3] == '-') {
                return index;
            }
        }
        return -1;
    }

    private void assertTransport(String... sequence) {
        assertEquals(List.of(sequence), requests.stream().map(Request::method).toList());
    }

    private void assertValidationErrorWithoutRequests(ToolResponse result) {
        assertTrue(requests.isEmpty());
        JsonNode payload = assertError("VALIDATION_ERROR", result);
        assertFalse(payload.path("message").asText().isBlank());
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
            String path = exchange.getRequestURI().getRawPath();
            byte[] raw = exchange.getRequestBody().readAllBytes();
            String body = new String(raw, StandardCharsets.UTF_8);
            requests.add(new Request(method, path, raw,
                    exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestHeaders().getFirst("Content-Type")));
            Response response;
            if (path.contains("milestones")) {
                response = milestoneResponse;
            } else if (UPLOADS_PATH.equals(path)) {
                long number = requests.stream().filter(request -> UPLOADS_PATH.equals(request.path())).count();
                if (overrideUpload != null) {
                    response = overrideUpload.withName(fileNameOf(body));
                } else if (failUploadAt == number) {
                    response = new Response(500, "{\"message\":\"upload failed\"}");
                } else {
                    response = uploadResponse.withName(fileNameOf(body));
                }
            } else if (NOTE_PATH.equals(path)) {
                response = noteResponse;
            } else {
                response = issueResponse;
            }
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

    private static String fileNameOf(String body) {
        int start = body.indexOf("filename=\"");
        if (start < 0) {
            return "unknown";
        }
        int end = body.indexOf('"', start + 10);
        return body.substring(start + 10, end).replace("\\\"", "\"");
    }

    private record Request(String method, String path, byte[] raw, String authorization, String contentType) {
        String rawBody() {
            return new String(raw, StandardCharsets.UTF_8);
        }
    }

    private record Response(int status, String body) {
        private Response withName(String name) {
            return new Response(status, body.replace("{name}", name));
        }
    }

    private static final String ISSUE_JSON = """
            {"id":99,"iid":7,"title":"Title","labels":[],"created_at":"2026-12-20T10:00:00Z",
             "web_url":"https://gitlab.example/group/subgroup/project/-/issues/7",
             "references":{"short":"#7"},"milestone":null,"description":""}
            """;

    private static final String NOTE_JSON = """
            {"id":55,"noteable_iid":7,"created_at":"2026-12-20T10:00:00Z"}
            """;

    private static final String UPLOAD_JSON = """
            {"alt":"file","url":"/uploads/abc123/{name}","full_path":"/group/subgroup/project/uploads/abc123/{name}",
             "markdown":"![{name}](https://gitlab.example/uploads/{name})"}
            """;
}
