package io.featureintel.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class LocalOnlyFilterTest {

    private static int status(String address, String host, String origin) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/projects");
        request.setServerName(host);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        new LocalOnlyFilter(address).doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void onlyThisComputersPagesAndToolsGetIn() throws Exception {
        assertThat(status("127.0.0.1", "localhost", null)).isEqualTo(200);
        assertThat(status("127.0.0.1", "127.0.0.1", "http://localhost:5173")).isEqualTo(200);
        assertThat(status("127.0.0.1", "localhost", "https://evil.example")).isEqualTo(403);
        assertThat(status("127.0.0.1", "localhost", "null")).isEqualTo(403);
        assertThat(status("127.0.0.1", "rebound.evil.example", null)).isEqualTo(403);
    }

    @Test
    void staysOutOfTheWayWhenListeningOnAnotherAddress() throws Exception {
        assertThat(status("0.0.0.0", "my-pc.lan", "http://my-pc.lan:8080")).isEqualTo(200);
    }
}
