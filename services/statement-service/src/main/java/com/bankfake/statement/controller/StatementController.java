package com.bankfake.statement.controller;

import com.bankfake.statement.dto.StatementEntryResponse;
import com.bankfake.statement.service.StatementService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/statements")
public class StatementController {

    private final StatementService service;

    public StatementController(StatementService service) {
        this.service = service;
    }

    @Operation(summary = "Extrato da conta (mais recentes primeiro)",
            description = "Paginado: page (>= 0, padrão 0) e size (1 a 100, padrão 50). Conta sem lançamentos retorna lista vazia.")
    @GetMapping("/{accountId}")
    public List<StatementEntryResponse> get(
            @PathVariable @NotBlank @Size(max = 100) String accountId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int size) {
        return service.statement(accountId, page, size);
    }
}
