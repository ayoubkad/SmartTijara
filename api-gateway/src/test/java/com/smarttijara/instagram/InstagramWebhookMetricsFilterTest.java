package com.smarttijara.instagram;

import static org.assertj.core.api.Assertions.assertThat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class InstagramWebhookMetricsFilterTest {
    @Test
    void countsRejectedDeliveryWithoutCustomerOrSignatureLabels() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var filter = new InstagramWebhookMetricsFilter(metrics);
        for (String path : List.of("/api/integrations/instagram/webhook", "/api/integrations/instagram/webhook/unified")) {
            var request = new MockHttpServletRequest("POST", path);
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> ((MockHttpServletResponse) res).setStatus(403));
        }
        assertThat(metrics.get("instagram.webhook.requests").counter().count()).isEqualTo(2);
        assertThat(metrics.get("instagram.webhook.delivery").tag("outcome", "signature_rejected").counter().count()).isEqualTo(2);
        assertThat(metrics.get("instagram.webhook.duration").timer().count()).isEqualTo(2);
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
