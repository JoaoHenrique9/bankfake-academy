package com.bankfake.account.controller;

import com.bankfake.account.dto.AccountResponse;
import com.bankfake.account.dto.AmountRequest;
import com.bankfake.account.dto.CreateAccountRequest;
import com.bankfake.account.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    @Operation(summary = "Cria uma conta",
            description = "Regra: um mesmo ownerUserId pode ter várias contas (cada chamada cria uma conta nova, "
                    + "com id próprio); não há verificação de duplicidade por titular.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse create(@Valid @RequestBody CreateAccountRequest request) {
        return service.create(request.ownerUserId(), request.initialBalance());
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable("id") UUID id) {
        return service.find(id);
    }

    @PostMapping("/{id}/debit")
    public AccountResponse debit(@PathVariable("id") UUID id, @Valid @RequestBody AmountRequest request) {
        return service.debit(id, request.amount());
    }

    @PostMapping("/{id}/credit")
    public AccountResponse credit(@PathVariable("id") UUID id, @Valid @RequestBody AmountRequest request) {
        return service.credit(id, request.amount());
    }
}
