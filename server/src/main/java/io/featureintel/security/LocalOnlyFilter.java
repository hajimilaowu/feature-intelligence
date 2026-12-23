package io.featureintel.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Set;

/**
 * Local mode has no sign-in, because only this computer can connect. A web page open in the person's browser runs on
 * this computer too, though: this filter turns away requests made by other sites, and by names that merely resolve to
 * 127.0.0.1 (DNS rebinding). When someone deliberately listens on another address, it stays out of the way.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(name = "fi.local", havingValue = "true")
class LocalOnlyFilter extends OncePerRequestFilter {

    private static final Set<String> THIS_COMPUTER = Set.of("localhost", "127.0.0.1", "[::1]", "::1", "0:0:0:0:0:0:0:1");

    private final boolean loopbackOnly;

    LocalOnlyFilter(@Value("${server.address:}") String address) {
        this.loopbackOnly = THIS_COMPUTER.contains(address);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !loopbackOnly;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (THIS_COMPUTER.contains(request.getServerName()) && (origin == null || fromThisComputer(origin))) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("""
                {"type":"about:blank","title":"Forbidden","status":403,"detail":"本机模式只接受来自 localhost 的访问"}""");
    }

    private static boolean fromThisComputer(String origin) {
        try {
            String host = URI.create(origin).getHost();
            return host != null && THIS_COMPUTER.contains(host);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
