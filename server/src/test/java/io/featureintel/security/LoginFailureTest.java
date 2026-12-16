package io.featureintel.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;

import static org.assertj.core.api.Assertions.assertThat;

class LoginFailureTest {

    @Test
    void aFailedLoginGoesBackToTheAppWithAShortReason() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        WebSecurityConfig.loginFailed(new MockHttpServletRequest(), response,
                new OAuth2AuthenticationException(new OAuth2Error("invalid_client"), "bad secret"));
        assertThat(response.getRedirectedUrl()).isEqualTo("/?login_error=invalid_client");

        MockHttpServletResponse other = new MockHttpServletResponse();
        WebSecurityConfig.loginFailed(new MockHttpServletRequest(), other, new BadCredentialsException("x"));
        assertThat(other.getRedirectedUrl()).isEqualTo("/?login_error=failed");

        MockHttpServletResponse odd = new MockHttpServletResponse();
        WebSecurityConfig.loginFailed(new MockHttpServletRequest(), odd,
                new OAuth2AuthenticationException(new OAuth2Error("<script>&x=1"), "odd"));
        assertThat(odd.getRedirectedUrl()).isEqualTo("/?login_error=scriptx1");
    }
}
