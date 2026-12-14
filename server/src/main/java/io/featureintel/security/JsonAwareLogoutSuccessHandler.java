package io.featureintel.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

import java.io.IOException;

/**
 * After sign-out, sends the browser to the identity provider's sign-out page (so the provider session ends too),
 * then back home. The web UI signs out with {@code fetch}, which cannot follow a cross-site redirect, so a request
 * that accepts JSON gets {@code {"redirect": "..."}} instead of a 302.
 */
class JsonAwareLogoutSuccessHandler extends OidcClientInitiatedLogoutSuccessHandler {

    JsonAwareLogoutSuccessHandler(ClientRegistrationRepository repository) {
        super(repository);
        setPostLogoutRedirectUri("{baseUrl}/");
    }

    @Override
    public void onLogoutSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException, ServletException {
        String accept = request.getHeader("Accept");
        if (accept == null || !accept.contains("application/json")) {
            super.onLogoutSuccess(request, response, authentication);
            return;
        }
        String target = determineTargetUrl(request, response, authentication);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"redirect\":\"" + target.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}");
    }
}
