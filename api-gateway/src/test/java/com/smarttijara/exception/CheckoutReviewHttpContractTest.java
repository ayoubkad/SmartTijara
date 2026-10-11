package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.smarttijara.order.CheckoutContextService;
import com.smarttijara.order.OrderService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.context.ApplicationContext;

/** Synthetic wire validation; no database, model, provider or commercial action. */
@SpringBootTest(classes = ResponseStatusExceptionMvcContractTest.MvcApplication.class, properties = {
        "spring.mvc.problemdetails.enabled=true", "spring.flyway.enabled=false"
})
@AutoConfigureMockMvc(addFilters = false)
@ExtendWith(OutputCaptureExtension.class)
class CheckoutReviewHttpContractTest {
    private static final String PATH = "/api/internal/conversations/checkout/review";
    @Autowired MockMvc mvc;
    @Autowired ApplicationContext application;
    @MockBean CheckoutContextService checkout;
    @MockBean OrderService orders;

    @Test void checkoutControllerIsPresentInRealMvcContext() {
        assertThat(application.getBeansOfType(com.smarttijara.order.CheckoutContextController.class)).hasSize(1);
    }

    private static String envelope(String decision) {
        return """
                {"sellerId":"00000000-0000-0000-0000-000000000001",
                 "conversationId":"00000000-0000-0000-0000-000000000002",
                 "sourceMessageId":"synthetic-source",
                 "requestId":"00000000-0000-0000-0000-000000000003",
                 "checkoutId":"00000000-0000-0000-0000-000000000004",
                 "summaryRequestId":"00000000-0000-0000-0000-000000000005",
                 "decision":%s}
                """.formatted(decision);
    }

    @Test void reviewIsPostOnly() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isMethodNotAllowed());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "null", "[]", "{}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"requested_changes\":false}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":\"true\",\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":1,\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":null,\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"explicit_approval\":false,\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"UNCLEAR\",\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"UNRECOGNIZED\",\"explicit_approval\":true,\"requested_changes\":false,\"ambiguous\":false}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"requested_changes\":false,\"ambiguous\":false,\"checkoutId\":\"synthetic-private-model-id\"}",
            "{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"requested_changes\":false,\"ambiguous\":false,\"message\":\"synthetic-private-content\"}"
    })
    void malformedDecisionCannotReachBusinessService(String decision, CapturedOutput output) throws Exception {
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(envelope(decision)))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(checkout, orders);
        assertThat(output).doesNotContain("synthetic-private-model-id", "synthetic-private-content");
    }

    @Test void missingTrustedVersionIsRejectedBeforeBusinessService() throws Exception {
        String body = envelope("{\"intent\":\"CONFIRM_ORDER\",\"explicit_approval\":true,\"requested_changes\":false,\"ambiguous\":false}")
                .replace("\"summaryRequestId\":\"00000000-0000-0000-0000-000000000005\",", "");
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(checkout, orders);
    }
}
