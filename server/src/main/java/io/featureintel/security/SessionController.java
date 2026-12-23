package io.featureintel.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tells the web UI whether people sign in, who is signed in, and what this installation offers: local (runs on the
 * person's own computer) and demo (can generate the demo project). Always public.
 */
@RestController
class SessionController {

    record SessionView(String login, CurrentUser.SignedIn user, String loginUrl, String logoutUrl,
                       boolean local, boolean demo) {
    }

    private final CurrentUser currentUser;
    private final boolean local;
    private final boolean demo;

    SessionController(CurrentUser currentUser, @Value("${fi.local:false}") boolean local,
                      @Value("${fi.demo.enabled:false}") boolean demo) {
        this.currentUser = currentUser;
        this.local = local;
        this.demo = demo;
    }

    @GetMapping("/api/v1/session")
    SessionView session() {
        if (!currentUser.loginRequired()) {
            return new SessionView("OFF", null, null, null, local, demo);
        }
        return new SessionView("OIDC", currentUser.get().orElse(null), "/oauth2/authorization/oidc", "/logout",
                local, demo);
    }
}
