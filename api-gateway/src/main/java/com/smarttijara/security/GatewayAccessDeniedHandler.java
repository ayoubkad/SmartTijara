package com.smarttijara.security;

import com.smarttijara.common.LogSanitizer;
import com.smarttijara.exception.ApiErrorCode;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class GatewayAccessDeniedHandler implements AccessDeniedHandler {

    private final ApiProblemResponseWriter apiProblemResponseWriter;

    @Override
    public void handle(HttpServletRequest request,
                       HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException, ServletException {
        if (response.isCommitted()) {
            log.debug("Skipping access-denied response because the response is already committed path={}",
                    LogSanitizer.sanitize(request.getRequestURI()));
            return;
        }

        String sellerId = AuthenticatedSellerResolver.currentSeller()
                .map(seller -> seller.sellerId().toString())
                .orElse("ANONYMOUS");
        log.warn("Access denied: seller={} path={} requestId={}",
                sellerId,
                LogSanitizer.sanitize(request.getRequestURI()),
                RequestLoggingFilter.getRequestId(request));

        apiProblemResponseWriter.write(
                request,
                response,
                HttpStatus.FORBIDDEN,
                ApiErrorCode.ACCESS_DENIED,
                "You are not allowed to access this resource."
        );
    }
}
