package io.featureintel.security;

import io.featureintel.shared.ForbiddenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenIdentityTest {

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    static TokenIdentity identity(SecurityProperties.PersonalTokens mode) {
        return new TokenIdentity(new SecurityProperties(SecurityProperties.IngestAuth.REQUIRED, null, null, null, null, mode));
    }

    static void request(String owner) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (owner != null) {
            request.setAttribute(TokenIdentity.OWNER_ATTRIBUTE, owner);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test
    void theTokenOwnerWinsOverTheClaimedEmail() {
        request("erin@test.local");
        assertThat(identity(SecurityProperties.PersonalTokens.REQUIRED).effectiveEmail("alice@test.local", true))
                .isEqualTo("erin@test.local");
    }

    @Test
    void sharedTokensAreTakenAtTheirWordOnlyWhenPersonalTokensAreOptional() {
        request(null);
        assertThat(identity(SecurityProperties.PersonalTokens.OPTIONAL).effectiveEmail(" Alice@Test.local ", true))
                .isEqualTo("alice@test.local");
        TokenIdentity strict = identity(SecurityProperties.PersonalTokens.REQUIRED);
        assertThatThrownBy(() -> strict.effectiveEmail("alice@test.local", true)).isInstanceOf(ForbiddenException.class);
        // Recording a session is still allowed, just not tied to a person.
        assertThat(strict.effectiveEmail("alice@test.local", false)).isNull();
    }
}
