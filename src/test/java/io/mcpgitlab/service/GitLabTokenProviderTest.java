package io.mcpgitlab.service;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Authentication modes and startup configuration validation. */
class GitLabTokenProviderTest {

    @Test
    void parsesBearerHeader() {
        assertEquals("abc", GitLabTokenProvider.bearerToken("Bearer abc"));
        assertEquals("abc", GitLabTokenProvider.bearerToken("bearer abc"));
        assertEquals("abc", GitLabTokenProvider.bearerToken("  BEARER   abc  "));
        assertNull(GitLabTokenProvider.bearerToken(null));
        assertNull(GitLabTokenProvider.bearerToken(""));
        assertNull(GitLabTokenProvider.bearerToken("Bearer"));
        assertNull(GitLabTokenProvider.bearerToken("Bearer   "));
        assertNull(GitLabTokenProvider.bearerToken("Basic dXNlcjpwYXNz"));
        assertNull(GitLabTokenProvider.bearerToken("abc"));
        assertNull(GitLabTokenProvider.bearerToken("Bearer a b"));
    }

    @Test
    void serviceModeUsesConfiguredToken() {
        GitLabTokenProvider provider = GitLabTokenProvider.service("svc-token");
        assertEquals(GitLabTokenProvider.AuthMode.SERVICE, provider.mode());
        assertEquals("svc-token", provider.token());
    }

    @Test
    void serviceModeWithoutTokenFailsStart() {
        for (String token : new String[]{null, "", "   "}) {
            IllegalStateException error = assertThrows(IllegalStateException.class,
                    () -> GitLabTokenProvider.service(token));
            assertTrue(error.getMessage().contains("TOKEN_GITLAB"));
        }
    }

    @Test
    void invalidModeFailsStart() {
        GitLabTokenProvider provider = new GitLabTokenProvider();
        provider.configuredMode = "users";
        provider.configuredToken = Optional.of("svc-token");
        IllegalStateException error = assertThrows(IllegalStateException.class, provider::init);
        assertTrue(error.getMessage().contains("GITLAB_AUTH_MODE"));
    }

    @Test
    void userModeStartsWithoutServiceTokenAndIgnoresIt() {
        GitLabTokenProvider provider = new GitLabTokenProvider();
        provider.configuredMode = "user";
        provider.configuredToken = Optional.of("svc-token");
        provider.init();
        assertEquals(GitLabTokenProvider.AuthMode.USER, provider.mode());
        // Without an active HTTP request there is no token; the service token is not substituted.
        GitLabServiceBase.GitLabException error = assertThrows(GitLabServiceBase.GitLabException.class,
                provider::token);
        assertEquals("GitLab connection required", error.getMessage());
    }

    @Test
    void userModeReadsTokenOfCurrentRequest() {
        String[] header = {"Bearer first"};
        GitLabTokenProvider provider = GitLabTokenProvider.user(() -> header[0]);
        assertEquals("first", provider.token());
        header[0] = "Bearer second";
        assertEquals("second", provider.token());
        header[0] = null;
        assertThrows(GitLabServiceBase.GitLabException.class, provider::token);
    }
}
