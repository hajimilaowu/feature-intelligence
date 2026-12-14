package io.featureintel.git;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EndpointExtractorTest {

    @Test
    void readsSpringMappingsWithTheClassPrefix() {
        String source = """
                package com.acme.org;

                @RestController
                @RequestMapping("/api/positions")
                public class PositionController {

                    @GetMapping("/{id}")
                    Position get(@PathVariable long id) { return null; }

                    @PostMapping(value = "/{id}/export")
                    void export(@PathVariable long id) {}

                    @RequestMapping(path = "/search", method = RequestMethod.PUT)
                    void search() {}
                }
                """;
        var endpoints = EndpointExtractor.extract("org/src/main/java/com/acme/org/PositionController.java", source);
        assertThat(endpoints).extracting(EndpointExtractor.Endpoint::method, EndpointExtractor.Endpoint::path)
                .contains(org.assertj.core.groups.Tuple.tuple("GET", "/api/positions/{id}"),
                        org.assertj.core.groups.Tuple.tuple("POST", "/api/positions/{id}/export"),
                        org.assertj.core.groups.Tuple.tuple("PUT", "/api/positions/search"));
        assertThat(endpoints.stream().filter(e -> e.method().equals("GET")).findFirst().orElseThrow().line()).isEqualTo(7);
    }

    @Test
    void readsJaxRs() {
        String source = """
                @Path("/payroll")
                public class PayrollResource {
                    @GET
                    @Path("/slips/{month}")
                    public Response slips(@PathParam("month") String month) { return null; }
                }
                """;
        assertThat(EndpointExtractor.extract("PayrollResource.java", source))
                .extracting(EndpointExtractor.Endpoint::method, EndpointExtractor.Endpoint::path)
                .contains(org.assertj.core.groups.Tuple.tuple("GET", "/payroll/slips/{month}"));
    }

    @Test
    void matchesVariablesAndIgnoresQueryHostAndTrailingSlash() {
        assertThat(EndpointExtractor.matches("/api/positions/{id}", "/api/positions/42")).isTrue();
        assertThat(EndpointExtractor.matches("/api/positions/{id}", "https://erp/api/positions/42/?a=1")).isTrue();
        assertThat(EndpointExtractor.matches("/api/positions/{id}", "/api/positions/42/export")).isFalse();
        assertThat(EndpointExtractor.matches("/api/positions", "/api/jobs")).isFalse();
    }

    @Test
    void onlyLooksAtMainSources() {
        assertThat(EndpointExtractor.isCandidate("org/src/main/java/A.java")).isTrue();
        assertThat(EndpointExtractor.isCandidate("org/src/test/java/ATest.java")).isFalse();
        assertThat(EndpointExtractor.isCandidate("web/src/a.ts")).isFalse();
    }
}
