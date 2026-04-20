package com.smarttijara.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smarttijara.exception.ApiErrorCode;
import com.smarttijara.exception.ApiProblemFactory;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ApiProblemResponseWriter {

    private final ObjectMapper objectMapper;
    private final ApiProblemFactory apiProblemFactory;

    public void write(HttpServletRequest request,
                      HttpServletResponse response,
                      HttpStatus status,
                      ApiErrorCode code,
                      String detail) throws IOException {
        if (response.isCommitted()) {
            return;
        }

        response.setStatus(status.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        objectMapper.writeValue(response.getWriter(), apiProblemFactory.create(status, code, detail, request));
    }
}
