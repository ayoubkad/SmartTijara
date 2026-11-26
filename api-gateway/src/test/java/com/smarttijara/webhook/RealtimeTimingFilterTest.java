package com.smarttijara.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

import com.smarttijara.conversation.RealtimeDiagnostics;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RealtimeTimingFilterTest {
    private final RealtimeTimingFilter filter = new RealtimeTimingFilter();

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void ingressTimestampExistsBeforeTheChainEvenWithDiagnosticsDisabled(boolean diagnosticsEnabled) throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/chat/webhook/synthetic-seller");
        var observed = new AtomicReference<Object>();
        long before = System.currentTimeMillis();
        try (var diagnostics = mockStatic(RealtimeDiagnostics.class)) {
            diagnostics.when(RealtimeDiagnostics::enabled).thenReturn(diagnosticsEnabled);
            filter.doFilter(request, new MockHttpServletResponse(),
                    (incoming, response) -> observed.set(incoming.getAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE)));
        }
        assertThat(observed.get()).isInstanceOf(Long.class);
        assertThat((Long) observed.get()).isBetween(before, System.currentTimeMillis());
    }

    @Test
    void clientHintsAndAnExistingAttributeCannotReplaceTheCurrentServerIngressTime() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/chat/webhook/synthetic-seller");
        request.addHeader("X-Received-At", Long.MAX_VALUE);
        request.setAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE, Long.MAX_VALUE);
        long before = System.currentTimeMillis();
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, response) -> {});
        assertThat((Long) request.getAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE))
                .isBetween(before, System.currentTimeMillis());
    }

    @Test
    void unrelatedRoutesDoNotAcquireWhatsAppIngressMetadata() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/orders");
        filter.doFilter(request, new MockHttpServletResponse(), (incoming, response) -> {});
        assertThat(request.getAttribute(RealtimeDiagnostics.RECEIVED_AT_ATTRIBUTE)).isNull();
    }
}
