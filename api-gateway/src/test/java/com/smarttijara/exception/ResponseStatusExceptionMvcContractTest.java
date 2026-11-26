package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.smarttijara.order.CheckoutContextController;
import com.smarttijara.order.CheckoutContextService;
import com.smarttijara.order.OrderController;
import com.smarttijara.order.OrderService;
import com.smarttijara.product.ProductCsvImportRequestExceptionHandler;
import com.smarttijara.security.RequestLoggingFilter;
import java.time.Clock;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Exercise Boot's real exception resolver order, rather than standalone advice invocation. */
@SpringBootTest(classes = ResponseStatusExceptionMvcContractTest.MvcApplication.class, properties = {
        "spring.mvc.problemdetails.enabled=true",
        "spring.flyway.enabled=false"
})
@AutoConfigureMockMvc(addFilters = false)
@ExtendWith(OutputCaptureExtension.class)
class ResponseStatusExceptionMvcContractTest {
    private static final String PREPARE_PATH = "/api/internal/conversations/checkout/prepare";
    private static final String PREPARE_REQUEST = """
            {
              "sellerId":"00000000-0000-0000-0000-000000000001",
              "conversationId":"00000000-0000-0000-0000-000000000002",
              "sourceMessageId":"synthetic-source",
              "requestId":"00000000-0000-0000-0000-000000000003",
              "deliveryName":"Synthetic recipient",
              "deliveryPhone":"0600000001",
              "shippingCity":"Synthetic city",
              "shippingAddress":"Synthetic address",
              "items":[{"productId":"00000000-0000-0000-0000-000000000004",
                        "productName":"Synthetic product","quantity":1}],
              "language":"fr"
            }
            """;

    @Autowired MockMvc mvc;
    @Autowired ApplicationContext application;
    @MockBean CheckoutContextService checkout;
    @MockBean OrderService orders;

    @Test void bootProblemDetailsHandlerIsPresentWithoutDatabaseConnections() {
        assertThat(application.getBeansOfType(ResponseEntityExceptionHandler.class).values())
                .anyMatch(handler -> handler.getClass().getName().contains("ProblemDetailsExceptionHandler"));
        assertThat(application.getBeansOfType(DataSource.class)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "INSTAGRAM_AI_ORDER_UNSUPPORTED", "INSTAGRAM_CHECKOUT_PHONE_REQUIRED",
            "CHECKOUT_NOT_READY", "CHECKOUT_SOURCE_UNAVAILABLE", "CHECKOUT_CONNECTION_CHANGED",
            "CHECKOUT_NEW_PURCHASE_REQUIRED", "CHECKOUT_NAME_REQUIRED", "CHECKOUT_CITY_REQUIRED",
            "CHECKOUT_ADDRESS_REQUIRED", "CHECKOUT_PHONE_NOT_PROVIDED", "CHECKOUT_CONFIRMATION_REQUIRED",
            "CHECKOUT_EXPIRED", "CHECKOUT_RECEIPT_INVALID", "CHECKOUT_SUMMARY_TOO_LONG",
            "CHECKOUT_SUMMARY_UNAVAILABLE", "CHECKOUT_PURCHASE_INTENT_REQUIRED", "CHECKOUT_SOURCE_SUPERSEDED",
            "CHECKOUT_CANCELLED", "CHECKOUT_REVIEW_CHANGED", "CHECKOUT_STATE_CHANGED",
            "INVALID_PRODUCT", "INVALID_QUANTITY", "OUT_OF_STOCK", "PRICE_CHANGED"
    })
    void checkoutConflictRetainsOnlyItsFixedBusinessCode(String reason, CapturedOutput output) throws Exception {
        when(checkout.prepare(any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, reason));

        mvc.perform(post(PREPARE_PATH).contentType(MediaType.APPLICATION_JSON).content(PREPARE_REQUEST)
                        .requestAttr(RequestLoggingFilter.REQUEST_ID_ATTRIBUTE, "synthetic-request-safe"))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"code\":\"" + reason + "\"}", true));

        assertThat(output).contains("event=GATEWAY_BUSINESS_REJECTION request_id=synthetic-request-safe status=409 reason=" + reason)
                .doesNotContain("Synthetic recipient", "0600000001", "Synthetic address", "synthetic-source");
    }

    @Test void commonOrderRouteRetainsTheSameConflictContract() throws Exception {
        when(orders.createOrder(any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "CHECKOUT_STATE_CHANGED"));
        mvc.perform(post("/api/internal/orders").contentType(MediaType.APPLICATION_JSON).content("""
                        {"sellerId":"00000000-0000-0000-0000-000000000001",
                         "conversationId":"00000000-0000-0000-0000-000000000002",
                         "idempotencyKey":"synthetic-order","deliveryName":"Synthetic recipient",
                         "deliveryPhone":"0600000001","shippingCity":"Synthetic city",
                         "shippingAddress":"Synthetic address"}
                        """))
                .andExpect(status().isConflict())
                .andExpect(content().json("{\"code\":\"CHECKOUT_STATE_CHANGED\"}", true));
    }

    @Test void arbitraryResponseStatusReasonStaysPrivate(CapturedOutput output) throws Exception {
        String privateReason = "synthetic-private-provider-reason";
        when(checkout.prepare(any())).thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, privateReason));
        mvc.perform(post(PREPARE_PATH).contentType(MediaType.APPLICATION_JSON).content(PREPARE_REQUEST))
                .andExpect(status().isConflict())
                .andExpect(content().string(""));
        assertThat(output).doesNotContain(privateReason, "event=GATEWAY_BUSINESS_REJECTION");
    }

    @Test void unsupportedMethodStillUsesFramework405ProblemDetails() throws Exception {
        mvc.perform(get(PREPARE_PATH))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test void invalidQueryParameterStillUsesFramework400ProblemDetails() throws Exception {
        mvc.perform(get("/api/internal/orders/active").param("sellerId", "invalid-uuid")
                        .param("conversationId", "00000000-0000-0000-0000-000000000002"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test void higherPriorityCsvAdviceRetainsItsImportContract() throws Exception {
        mvc.perform(post("/api/products/bulk-import"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CSV_INVALID_SCHEMA"))
                .andExpect(jsonPath("$.type").doesNotExist());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
            RedisAutoConfiguration.class, RedisRepositoriesAutoConfiguration.class,
            SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class,
            ManagementWebSecurityAutoConfiguration.class
    })
    @ComponentScan(basePackageClasses = GlobalExceptionHandler.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = RestControllerAdvice.class))
    @Import({ApiProblemFactory.class, CheckoutContextController.class, OrderController.class,
            ProductCsvImportRequestExceptionHandler.class, SyntheticCsvController.class})
    static class MvcApplication {
        @Bean Clock clock() { return Clock.systemUTC(); }
    }

    @RestController
    static class SyntheticCsvController {
        @PostMapping("/api/products/bulk-import") void missingCsv() throws MissingServletRequestPartException {
            throw new MissingServletRequestPartException("file");
        }
    }
}
