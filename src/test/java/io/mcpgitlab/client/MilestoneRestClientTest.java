package io.mcpgitlab.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies the milestone REST list URL and pagination header. */
class MilestoneRestClientTest {

    private HttpServer server;
    private String query;
    private String path;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    @Test
    void encodesNestedProjectAndPassesParentMilestoneQuery() {
        LocalReadClient client = new LocalReadClient("http://127.0.0.1:" + server.getAddress().getPort());

        GitLabRestClientBase.RestResponse response = client.listProjectMilestones("token", "group/subgroup/project", 100, 2);

        assertEquals(200, response.status());
        assertEquals("3", response.nextPage());
        assertEquals("/api/v4/projects/group%2Fsubgroup%2Fproject/milestones", path);
        Map<String, String> parameters = Arrays.stream(query.split("&"))
                .map(part -> part.split("=", 2))
                .collect(Collectors.toMap(pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
        assertEquals(Map.of("include_parent_milestones", "true", "per_page", "100", "page", "2"), parameters);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            query = exchange.getRequestURI().getRawQuery();
            path = exchange.getRequestURI().getRawPath();
            exchange.getResponseHeaders().add("x-next-page", "3");
            byte[] body = "[]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    /** REST client pointed at a local HTTP stub. */
    static final class LocalReadClient extends GitLabRestReadClient {
        LocalReadClient(String baseUri) {
            this.baseUri = baseUri;
        }
    }
}