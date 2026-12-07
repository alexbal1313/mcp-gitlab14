package io.mcpgitlab.service;

import io.quarkus.runtime.Startup;
import io.quarkus.vertx.http.runtime.CurrentVertxRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ContextNotActiveException;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Source of the GitLab token for the current tool invocation.
 *
 * <p>In {@code service} mode the token comes from {@code gitlab.token}.
 * In {@code user} mode the token comes from the {@code Authorization: Bearer}
 * header of the MCP HTTP request that carried the {@code tools/call}.
 * The user token is never stored: it is read from the request on every
 * access to GitLab.
 */
@Startup
@ApplicationScoped
public class GitLabTokenProvider {

    /** GitLab authentication mode. */
    public enum AuthMode {
        SERVICE("service"),
        USER("user");

        private final String value;

        AuthMode(String value) {
            this.value = value;
        }

        /**
         * Configuration value of the mode.
         *
         * @return {@code service} or {@code user}
         */
        public String value() {
            return value;
        }

        static AuthMode parse(String raw) {
            String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            for (AuthMode mode : values()) {
                if (mode.value.equals(normalized)) {
                    return mode;
                }
            }
            throw new IllegalStateException("Invalid gitlab.auth.mode (GITLAB_AUTH_MODE) value: '" + raw
                    + "'. Allowed values: service, user");
        }
    }

    static final String CONNECTION_REQUIRED = "CONNECTION_REQUIRED";
    static final String MISSING_TOKEN = "missing_token";
    static final String TOKEN_REJECTED = "token_rejected";

    private static final String BEARER_PREFIX = "bearer ";

    @ConfigProperty(name = "gitlab.auth.mode", defaultValue = "service")
    String configuredMode;

    @ConfigProperty(name = "gitlab.token")
    Optional<String> configuredToken;

    @Inject
    CurrentVertxRequest currentVertxRequest;

    private AuthMode mode;
    private String serviceToken;
    private Supplier<String> authorizationHeader;

    /**
     * Validates the configuration at startup: an invalid mode or {@code service}
     * mode without {@code TOKEN_GITLAB} stops the application with a clear error.
     */
    @PostConstruct
    void init() {
        mode = AuthMode.parse(configuredMode);
        serviceToken = configuredToken == null ? null
                : configuredToken.map(String::trim).filter(value -> !value.isEmpty()).orElse(null);
        if (mode == AuthMode.SERVICE && serviceToken == null) {
            throw new IllegalStateException("gitlab.auth.mode=service requires a service token: set TOKEN_GITLAB "
                    + "(gitlab.token) or use GITLAB_AUTH_MODE=user");
        }
        if (mode == AuthMode.USER) {
            serviceToken = null;
        }
        authorizationHeader = this::currentAuthorizationHeader;
    }

    /**
     * Current authentication mode.
     *
     * @return mode read at startup
     */
    public AuthMode mode() {
        return mode;
    }

    /**
     * GitLab token for the current invocation.
     *
     * @return service token ({@code service}) or the caller token from the request ({@code user})
     * @throws GitLabServiceBase.GitLabException {@code CONNECTION_REQUIRED} with reason
     *         {@code missing_token} when {@code user} mode receives a request without a token
     */
    public String token() {
        if (mode == AuthMode.SERVICE) {
            return serviceToken;
        }
        String token = bearerToken(authorizationHeader.get());
        if (token == null) {
            throw connectionRequired(MISSING_TOKEN);
        }
        return token;
    }

    /**
     * Error for a GitLab authentication rejection (HTTP 401) in the current mode.
     *
     * @return {@code CONNECTION_REQUIRED}/{@code token_rejected} in {@code user} mode,
     *         {@code AUTH_FAILED} in {@code service} mode
     */
    GitLabServiceBase.GitLabException unauthorized() {
        if (mode == AuthMode.USER) {
            return connectionRequired(TOKEN_REJECTED);
        }
        return new GitLabServiceBase.GitLabException("AUTH_FAILED", "GitLab service token was rejected");
    }

    static GitLabServiceBase.GitLabException connectionRequired(String reason) {
        return new GitLabServiceBase.GitLabException(CONNECTION_REQUIRED, "GitLab connection required",
                Map.of("reason", reason));
    }

    /**
     * Extracts the token from an {@code Authorization} header value.
     *
     * @param header header value or {@code null}
     * @return token without the scheme; {@code null} when the header is absent,
     *         the scheme is not {@code Bearer}, or the token is empty
     */
    static String bearerToken(String header) {
        if (header == null) {
            return null;
        }
        String value = header.trim();
        if (value.length() <= BEARER_PREFIX.length()
                || !value.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return null;
        }
        String token = value.substring(BEARER_PREFIX.length()).trim();
        return token.isEmpty() || token.contains(" ") ? null : token;
    }

    private String currentAuthorizationHeader() {
        if (currentVertxRequest == null) {
            return null;
        }
        try {
            RoutingContext context = currentVertxRequest.getCurrent();
            return context == null ? null : context.request().getHeader("Authorization");
        } catch (ContextNotActiveException exception) {
            return null;
        }
    }

    /**
     * {@code service}-mode provider with a fixed token — for tests without CDI.
     *
     * @param token service token
     * @return provider
     */
    static GitLabTokenProvider service(String token) {
        GitLabTokenProvider provider = new GitLabTokenProvider();
        provider.configuredMode = "service";
        provider.configuredToken = Optional.ofNullable(token);
        provider.init();
        return provider;
    }

    /**
     * {@code user}-mode provider with a fixed header source — for tests without CDI.
     *
     * @param header source of the {@code Authorization} header value
     * @return provider
     */
    static GitLabTokenProvider user(Supplier<String> header) {
        GitLabTokenProvider provider = new GitLabTokenProvider();
        provider.configuredMode = "user";
        provider.configuredToken = Optional.empty();
        provider.init();
        provider.authorizationHeader = header;
        return provider;
    }
}
