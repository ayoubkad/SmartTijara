package com.smarttijara.testsupport;

import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

public final class CsrfTestSupport {

    private static final String XSRF_COOKIE_NAME = "XSRF-TOKEN";
    private static final String XSRF_HEADER_NAME = "X-XSRF-TOKEN";

    private CsrfTestSupport() {
    }

    public static RequestSpecification givenWithCsrf(int port) {
        Response csrfResponse = RestAssured.given()
                .baseUri("http://localhost")
                .port(port)
                .when()
                .get("/health");
        String csrfToken = csrfResponse.cookie(XSRF_COOKIE_NAME);

        return RestAssured.given()
                .baseUri("http://localhost")
                .port(port)
                .cookie(XSRF_COOKIE_NAME, csrfToken)
                .header(XSRF_HEADER_NAME, csrfToken);
    }
}
