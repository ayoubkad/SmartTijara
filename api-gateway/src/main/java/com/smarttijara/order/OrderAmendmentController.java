package com.smarttijara.order;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class OrderAmendmentController {
    private final OrderAmendmentService service;

    @PostMapping("/api/internal/orders/amend")
    public OrderAmendmentService.Result amend(@Valid @RequestBody AmendOrderRequest request) {
        return service.amend(request);
    }
}
