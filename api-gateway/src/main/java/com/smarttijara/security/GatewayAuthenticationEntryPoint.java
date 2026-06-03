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
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class GatewayAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ApiProblemResponseWriter apiProblemResponseWriter;

    @Override
    public void commence(HttpServletRequest request,
                         HttpServletResponse response,
                         AuthenticationException authException) throws IOException, ServletException {
        if (response.isCommitted()) {
            log.debug("Skipping authentication challenge because the response is already committed path={}",
                    LogSanitizer.sanitize(request.getRequestURI()));
            return;
        }

        log.warn("Authentication required: path={} remoteAddr={} requestId={}",
                LogSanitizer.sanitize(request.getRequestURI()),
                LogSanitizer.sanitize(request.getRemoteAddr()),
                RequestLoggingFilter.getRequestId(request));

        apiProblemResponseWriter.write(
                request,
                response,
                HttpStatus.UNAUTHORIZED,
                ApiErrorCode.AUTH_REQUIRED,
                "Authentication is required to access this resource."
        );
    }
}
