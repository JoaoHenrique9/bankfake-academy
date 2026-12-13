package com.bankfake.transfer.controller;

import com.bankfake.transfer.dto.TransferRequest;
import com.bankfake.transfer.dto.TransferResponse;
import com.bankfake.transfer.dto.TransferResult;
import com.bankfake.transfer.service.TransferService;
import com.bankfake.transfer.service.TransferOrchestrator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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
@RequestMapping("/transfers")
public class TransferController {

    private final TransferOrchestrator orchestrator;
    private final TransferService service;

    public TransferController(TransferOrchestrator orchestrator, TransferService service) {
        this.orchestrator = orchestrator;
        this.service = service;
    }

    /** 201 para qualquer desfecho registrado (COMPLETED, DENIED, FAILED); erros de regra via ProblemHandler. */
    @Operation(summary = "Realiza uma transferência",
            description = "Retorna 201 para todo desfecho registrado: o campo status do corpo indica COMPLETED, DENIED "
                    + "(negada pela análise de fraude, sem movimentação de saldo) ou FAILED. Validação → 400; conta "
                    + "inexistente → 404; saldo insuficiente ou origem = destino → 422.")
    @ApiResponse(responseCode = "201", description = "Transferência registrada (veja status: COMPLETED, DENIED ou FAILED)")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TransferResult create(@RequestBody TransferRequest request) {
        return orchestrator.execute(request);
    }

    @GetMapping("/{id}")
    public TransferResponse get(@PathVariable("id") UUID id) {
        return service.find(id);
    }
}
