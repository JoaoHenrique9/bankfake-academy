package com.bankfake.transfer.service;

import com.bankfake.common.BusinessRuleException;
import com.bankfake.common.NotFoundException;
import com.bankfake.transfer.client.AccountClient;
import com.bankfake.transfer.client.ExternalBankClient;
import com.bankfake.transfer.client.FraudClient;
import com.bankfake.transfer.dto.AccountDto;
import com.bankfake.transfer.dto.TransferRequest;
import com.bankfake.transfer.dto.TransferResult;
import com.bankfake.transfer.event.TransferEvent;
import com.bankfake.transfer.event.TransferEventPublisher;
import com.bankfake.transfer.model.Transfer;
import com.bankfake.transfer.model.TransferStatus;
import com.bankfake.transfer.repository.TransferRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.ConstraintViolationException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;

/**
 * Fluxo: validar, contas existem, fraude, banco externo (interbancária), débito, crédito.
 * Não é transacional: o dinheiro mora em outro serviço, então a consistência vem de compensação.
 */
@Service
public class TransferOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(TransferOrchestrator.class);
    private static final String CURRENCY = "BRL";

    private final AccountClient accounts;
    private final FraudClient fraud;
    private final ExternalBankClient externalBank;
    private final TransferRepository repository;
    private final TransferEventPublisher publisher;
    private final MeterRegistry meters;
    private final Counter compensationFailed;
    private final boolean lite;

    public TransferOrchestrator(AccountClient accounts, FraudClient fraud, ExternalBankClient externalBank,
            TransferRepository repository, TransferEventPublisher publisher, MeterRegistry meters,
            @Value("${bankfake.profile:full}") String profile) {
        this.accounts = accounts;
        this.fraud = fraud;
        this.externalBank = externalBank;
        this.repository = repository;
        this.publisher = publisher;
        this.meters = meters;
        this.compensationFailed = meters.counter("bankfake.transfers.compensation.failed");
        this.lite = "lite".equalsIgnoreCase(profile);
        for (TransferStatus status : TransferStatus.values()) {
            if (status != TransferStatus.PENDING) {
                counter(status); // expõe as 3 séries finais em 0 desde o início
            }
        }
    }

    public TransferResult execute(TransferRequest request) {
        validate(request);
        UUID from = request.fromAccountId();
        UUID to = request.toAccountId();
        BigDecimal amount = request.amount();

        // 404 antes de qualquer efeito colateral
        AccountDto source = accounts.get(from);
        accounts.get(to);

        // pré-checagem: evita pagamento externo aceito sem débito possível (o 422 do débito cobre corridas)
        if (source.balance() != null && source.balance().compareTo(amount) < 0) {
            throw new BusinessRuleException("Saldo insuficiente na conta " + from);
        }

        UUID transferId = UUID.randomUUID();

        if (!lite) {
            try {
                if (fraud.check(from, amount).denied()) {
                    return finish(transferId, request, TransferStatus.DENIED);
                }
                if (request.interbank()) {
                    externalBank.send(transferId, from, to, amount);
                }
            } catch (RuntimeException e) {
                // nada foi movimentado ainda: falha limpa (inclui circuito aberto / timeout após retries)
                log.warn("Transferência {} falhou antes do débito: {}", transferId, e.toString());
                return finish(transferId, request, TransferStatus.FAILED);
            }
        }

        // linha PENDING antes do débito: se o débito terminar de forma ambígua, a transferência fica rastreável
        repository.save(new Transfer(transferId, from.toString(), to.toString(), amount.setScale(2),
                request.interbank(), TransferStatus.PENDING, Instant.now()));
        try {
            accounts.debit(from, amount);
        } catch (NotFoundException | BusinessRuleException definite) {
            // saldo insuficiente (422) e conta inexistente (404): nada foi debitado, sem registro e sem evento
            repository.deleteById(transferId);
            throw definite;
        } catch (RuntimeException ambiguous) {
            // timeout/5xx: o débito pode ter sido aplicado; a linha fica PENDING para conciliação
            log.error("DÉBITO AMBÍGUO na transferência {}: {} de {} pode ter sido debitado; status PENDING",
                    transferId, amount, from, ambiguous);
            meters.counter("bankfake.transfers.debit.ambiguous").increment();
            throw ambiguous;
        }

        try {
            accounts.credit(to, amount);
        } catch (RuntimeException creditFailure) {
            if (isDefiniteRejection(creditFailure)) {
                log.error("Crédito rejeitado na transferência {}; compensando origem {}", transferId, from,
                        creditFailure);
                compensate(transferId, from, to, amount);
            } else {
                // timeout/erro de conexão: o crédito pode ter sido aplicado; compensar pagaria duas vezes
                log.error("COMPENSAÇÃO NÃO EXECUTADA (crédito ambíguo) transferência {}: {} debitado de {}, "
                        + "destino {} indeterminado", transferId, amount, from, to, creditFailure);
                compensationFailed.increment();
            }
            return finish(transferId, request, TransferStatus.FAILED);
        }
        return finish(transferId, request, TransferStatus.COMPLETED);
    }

    private Counter counter(TransferStatus status) {
        return meters.counter("bankfake.transfers", "outcome", status.name().toLowerCase());
    }

    /** Rejeição definitiva = resposta HTTP do account-service (404/422 mapeados ou qualquer 4xx/5xx). */
    private static boolean isDefiniteRejection(RuntimeException e) {
        return e instanceof NotFoundException || e instanceof BusinessRuleException
                || e instanceof HttpStatusCodeException;
    }

    private void compensate(UUID transferId, UUID from, UUID to, BigDecimal amount) {
        try {
            accounts.credit(from, amount);
        } catch (RuntimeException e) {
            // dinheiro fora de conta: exige intervenção manual
            log.error("COMPENSAÇÃO FALHOU na transferência {}: {} debitado de {} (destino {}) e não devolvido",
                    transferId, amount, from, to, e);
            compensationFailed.increment();
        }
    }

    private TransferResult finish(UUID transferId, TransferRequest request, TransferStatus status) {
        Instant now = Instant.now();
        Transfer transfer = repository.findById(transferId).orElseGet(() -> new Transfer(transferId,
                request.fromAccountId().toString(), request.toAccountId().toString(),
                request.amount().setScale(2), request.interbank(), status, now));
        transfer.setStatus(status);
        repository.save(transfer);
        counter(status).increment();
        if (!lite) {
            publisher.publish(new TransferEvent(UUID.randomUUID().toString(),
                    status == TransferStatus.COMPLETED ? "COMPLETED" : "FAILED", transferId.toString(),
                    request.fromAccountId().toString(), request.toAccountId().toString(), request.amount(),
                    CURRENCY, now));
        }
        return new TransferResult(transferId, status);
    }

    private static void validate(TransferRequest r) {
        if (r == null || r.fromAccountId() == null || r.toAccountId() == null) {
            throw invalid("fromAccountId e toAccountId são obrigatórios");
        }
        BigDecimal amount = r.amount();
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
            throw invalid("amount deve ser positivo com no máximo 2 casas decimais");
        }
        if (r.fromAccountId().equals(r.toAccountId())) {
            throw new BusinessRuleException("Conta de origem e destino devem ser diferentes");
        }
    }

    private static ConstraintViolationException invalid(String message) {
        return new ConstraintViolationException(message, null);
    }
}
