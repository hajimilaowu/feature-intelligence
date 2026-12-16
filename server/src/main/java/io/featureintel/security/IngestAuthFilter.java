package io.featureintel.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Requires an API token on the endpoints machines call: AI tool hooks and git/CI webhooks. The token is read from
 * {@code Authorization: Bearer}, {@code X-FI-Token}, {@code X-Gitlab-Token} (GitLab's secret token field) or a
 * {@code token} query parameter (for CI systems that only allow a URL).
 * <p>
 * GitHub webhooks cannot send a custom header; they sign the body instead. When {@code fi.security.github-webhook-secret}
 * is set, a webhook call carrying {@code X-Hub-Signature-256} is accepted if, and only if, the signature matches.
 */
@Component
class IngestAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IngestAuthFilter.class);
    static final List<String> PROTECTED = List.of("/api/v1/harness/hooks", "/api/v1/harness/context",
            "/api/v1/harness/lookup", "/api/v1/harness/impacts", "/api/v1/harness/impacts/",
            "/api/v1/harness/progress", "/api/v1/harness/requirement-changes", "/api/v1/webhooks/");

    private final SecurityProperties properties;
    private final ApiTokenService tokens;

    IngestAuthFilter(SecurityProperties properties, ApiTokenService tokens) {
        this.properties = properties;
        this.tokens = tokens;
        if (properties.ingestAuth() == SecurityProperties.IngestAuth.OFF) {
            log.warn("fi.security.ingest-auth is OFF: hook and webhook endpoints accept calls without a token. Use only for local demos.");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (properties.ingestAuth() == SecurityProperties.IngestAuth.OFF) {
            return true;
        }
        String path = path(request);
        return PROTECTED.stream().noneMatch(p -> p.endsWith("/") ? path.startsWith(p) : path.equals(p));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String signature = request.getHeader("X-Hub-Signature-256");
        if (signature != null && properties.githubWebhookSecret() != null && path(request).startsWith("/api/v1/webhooks/")) {
            CachedBodyRequest cached = CachedBodyRequest.of(request);
            if (cached == null) {
                response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                return;
            }
            if (GithubSignature.valid(properties.githubWebhookSecret(), cached.body(), signature)) {
                chain.doFilter(cached, response);
                return;
            }
            reject(response, "The X-Hub-Signature-256 signature does not match the configured GitHub webhook secret.");
            return;
        }
        var verified = tokens.check(token(request));
        if (verified.isPresent()) {
            if (verified.get().ownerEmail() != null) {
                request.setAttribute(TokenIdentity.OWNER_ATTRIBUTE, verified.get().ownerEmail());
            }
            chain.doFilter(request, response);
            return;
        }
        reject(response, "A valid API token is required. Create one with POST /api/v1/admin/tokens.");
    }

    private static String path(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }

    private static void reject(HttpServletResponse response, String detail) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("""
                {"type":"about:blank","title":"Unauthorized","status":401,"detail":"%s"}""".formatted(detail));
    }

    static String token(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        for (String header : List.of("X-FI-Token", "X-Gitlab-Token")) {
            String v = request.getHeader(header);
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return request.getParameter("token");
    }
}
