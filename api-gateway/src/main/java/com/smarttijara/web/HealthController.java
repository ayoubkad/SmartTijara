package com.smarttijara.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {

    @GetMapping("/health")
    HealthResponse health() {
        return new HealthResponse("ok", "api-gateway");
    }

    private record HealthResponse(String status, String service) {
    }
}
