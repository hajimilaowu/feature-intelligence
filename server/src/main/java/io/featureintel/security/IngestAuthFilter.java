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
 */
@Component
class IngestAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IngestAuthFilter.class);
    static final List<String> PROTECTED = List.of("/api/v1/harness/hooks", "/api/v1/harness/context", "/api/v1/webhooks/");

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
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return PROTECTED.stream().noneMatch(p -> p.endsWith("/") ? path.startsWith(p) : path.equals(p));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (tokens.verify(token(request))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("""
                {"type":"about:blank","title":"Unauthorized","status":401,"detail":"A valid API token is required. Create one with POST /api/v1/admin/tokens."}""");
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
