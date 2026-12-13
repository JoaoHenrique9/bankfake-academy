package com.bankfake.fraud.controller;

import com.bankfake.fraud.dto.FraudCheckRequest;
import com.bankfake.fraud.dto.FraudResult;
import com.bankfake.fraud.service.FraudService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/fraud")
public class FraudController {

    private final FraudService service;

    public FraudController(FraudService service) {
        this.service = service;
    }

    @PostMapping("/check")
    public FraudResult check(@Valid @RequestBody FraudCheckRequest request) {
        return service.check(request.accountId(), request.amount());
    }
}
