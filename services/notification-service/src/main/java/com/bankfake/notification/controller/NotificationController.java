package com.bankfake.notification.controller;

import com.bankfake.notification.dto.NotificationResponse;
import com.bankfake.notification.service.NotificationService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @Operation(summary = "Notificações da conta (mais recentes primeiro)",
            description = "accountId é obrigatório e não pode ser vazio (400). Paginado: page (>= 0, padrão 0) e size (1 a 100, padrão 50).")
    @GetMapping
    public List<NotificationResponse> list(
            @RequestParam @NotBlank @Size(max = 100) String accountId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int size) {
        return service.list(accountId, page, size);
    }
}
