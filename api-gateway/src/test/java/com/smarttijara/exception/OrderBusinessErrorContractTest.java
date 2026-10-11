package com.smarttijara.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.smarttijara.order.DiscountNotAllowedException;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class OrderBusinessErrorContractTest {
    @RestController
    static class SyntheticOrderController {
        @PostMapping("/synthetic/order/discount")
        void rejectDiscount() {
            throw new DiscountNotAllowedException("synthetic-private-business-details");
        }
        @PostMapping("/synthetic/order/state") void rejectChangedState() {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"CHECKOUT_STATE_CHANGED");
        }
    }

    @Test void discountRejectionIs422WithOnlyTheFixedBusinessCode() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new SyntheticOrderController())
                .setControllerAdvice(new GlobalExceptionHandler(new ApiProblemFactory(Clock.systemUTC())))
                .build();
        var response = mvc.perform(post("/synthetic/order/discount"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(content().json("{\"code\":\"DISCOUNT_NOT_ALLOWED\"}", true))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("synthetic-private-business-details");
    }
    @Test void changedConversationIs409WithTheExistingFixedBusinessCode() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new SyntheticOrderController())
                .setControllerAdvice(new GlobalExceptionHandler(new ApiProblemFactory(Clock.systemUTC()))).build();
        mvc.perform(post("/synthetic/order/state")).andExpect(status().isConflict())
                .andExpect(content().json("{\"code\":\"CHECKOUT_STATE_CHANGED\"}",true));
    }
}
