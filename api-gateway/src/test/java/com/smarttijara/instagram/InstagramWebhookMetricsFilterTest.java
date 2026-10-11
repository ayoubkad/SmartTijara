package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InstagramWebhookMetricsFilterTest {
    @Test
    void countsRejectedDeliveryWithoutCustomerOrSignatureLabels() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var filter = new InstagramWebhookMetricsFilter(metrics);
        var request = new MockHttpServletRequest("POST", "/api/integrations/instagram/webhook");
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> ((MockHttpServletResponse) res).setStatus(403));
        assertThat(metrics.get("instagram.webhook.requests").counter().count()).isEqualTo(1);
        assertThat(metrics.get("instagram.webhook.delivery").tag("outcome", "signature_rejected").counter().count()).isEqualTo(1);
        assertThat(metrics.get("instagram.webhook.duration").timer().count()).isEqualTo(1);
        assertThat(metrics.getMeters().stream().flatMap(m -> m.getId().getTags().stream()).map(t -> t.getKey()).toList())
                .containsOnly("outcome");
    }

    @Test
    void doesNotCountVerificationOrUnrelatedRequests() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var filter = new InstagramWebhookMetricsFilter(metrics);
        for (var request : new MockHttpServletRequest[]{
                new MockHttpServletRequest("GET", "/api/integrations/instagram/webhook"),
                new MockHttpServletRequest("POST", "/api/auth/login")}) {
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {});
        }
        assertThat(metrics.getMeters()).isEmpty();
    }
}
