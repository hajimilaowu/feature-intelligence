package io.featureintel.security;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tells the web UI whether people sign in, and who is signed in. Always public. */
@RestController
class SessionController {

    record SessionView(String login, CurrentUser.SignedIn user, String loginUrl, String logoutUrl) {
    }

    private final CurrentUser currentUser;

    SessionController(CurrentUser currentUser) {
        this.currentUser = currentUser;
    }

    @GetMapping("/api/v1/session")
    SessionView session() {
        if (!currentUser.loginRequired()) {
            return new SessionView("OFF", null, null, null);
        }
        return new SessionView("OIDC", currentUser.get().orElse(null), "/oauth2/authorization/oidc", "/logout");
    }
}
