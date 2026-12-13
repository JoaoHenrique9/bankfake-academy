package com.bankfake.transfer;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bankfake.common.BusinessRuleException;
import com.bankfake.common.NotFoundException;
import com.bankfake.transfer.client.AccountClient;
import com.bankfake.transfer.client.ExternalBankClient;
import com.bankfake.transfer.client.FraudClient;
import com.bankfake.transfer.dto.AccountDto;
import com.bankfake.transfer.dto.FraudDecision;
import com.bankfake.transfer.dto.TransferRequest;
import com.bankfake.transfer.dto.TransferResult;
import com.bankfake.transfer.event.TransferEvent;
import com.bankfake.transfer.event.TransferEventPublisher;
import com.bankfake.transfer.model.Transfer;
import com.bankfake.transfer.model.TransferStatus;
import com.bankfake.transfer.repository.TransferRepository;
import com.bankfake.transfer.service.TransferOrchestrator;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.ConstraintViolationException;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

class TransferOrchestratorTest {

    private final UUID from = UUID.randomUUID();
    private final UUID to = UUID.randomUUID();
    private final BigDecimal amount = new BigDecimal("100.00");

    private AccountClient accounts;
    private FraudClient fraud;
    private ExternalBankClient bank;
    private TransferRepository repository;
    private TransferEventPublisher publisher;
    private SimpleMeterRegistry meters;
    private TransferOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountClient.class);
        fraud = mock(FraudClient.class);
        bank = mock(ExternalBankClient.class);
        repository = mock(TransferRepository.class);
        publisher = mock(TransferEventPublisher.class);
        meters = new SimpleMeterRegistry();
        orchestrator = new TransferOrchestrator(accounts, fraud, bank, repository, publisher, meters, "full");
        when(fraud.check(any(), any())).thenReturn(new FraudDecision(10, "APPROVE"));
        when(accounts.get(any())).thenAnswer(i -> new AccountDto(i.getArgument(0), "u", new BigDecimal("1000.00")));
    }

    private TransferRequest request(boolean interbank) {
        return new TransferRequest(from, to, amount, interbank);
    }

    private double count(String outcome) {
        return meters.counter("bankfake.transfers", "outcome", outcome).count();
    }

    private TransferEvent publishedEvent() {
        ArgumentCaptor<TransferEvent> captor = ArgumentCaptor.forClass(TransferEvent.class);
        verify(publisher).publish(captor.capture());
        return captor.getValue();
    }

    @Test
    void completesAndPublishesCompletedEvent() {
        TransferResult result = orchestrator.execute(request(true));

        assertThat(result.status()).isEqualTo(TransferStatus.COMPLETED);
        InOrder order = inOrder(accounts, bank);
        order.verify(bank).send(any(), eq(from), eq(to), eq(amount));
        order.verify(accounts).debit(from, amount);
        order.verify(accounts).credit(to, amount);
        TransferEvent event = publishedEvent();
        assertThat(event.type()).isEqualTo("COMPLETED");
        assertThat(event.transferId()).isEqualTo(result.transferId().toString());
        assertThat(event.fromAccountId()).isEqualTo(from.toString());
        assertThat(event.toAccountId()).isEqualTo(to.toString());
        assertThat(event.amount()).isEqualByComparingTo(amount);
        assertThat(event.currency()).isEqualTo("BRL");
        verify(repository, times(2)).save(any(Transfer.class)); // PENDING antes do débito, depois COMPLETED
        assertThat(count("completed")).isEqualTo(1);
    }

    @Test
    void deniedByFraudPublishesFailedAndDoesNotDebit() {
        when(fraud.check(any(), any())).thenReturn(new FraudDecision(95, "DENY"));

        TransferResult result = orchestrator.execute(request(true));

        assertThat(result.status()).isEqualTo(TransferStatus.DENIED);
        verify(accounts, never()).debit(any(), any());
        verify(accounts, never()).credit(any(), any());
        verifyNoInteractions(bank);
        assertThat(publishedEvent().type()).isEqualTo("FAILED");
        assertThat(count("denied")).isEqualTo(1);
    }

    @Test
    void insufficientFundsReturns422AndPublishesNothing() {
        when(accounts.debit(from, amount)).thenThrow(new BusinessRuleException("Saldo insuficiente"));

        assertThatThrownBy(() -> orchestrator.execute(request(false))).isInstanceOf(BusinessRuleException.class);

        verifyNoInteractions(publisher);
        verify(accounts, never()).credit(any(), any());
        verify(repository).deleteById(any()); // a linha PENDING não sobrevive a uma rejeição definitiva
    }

    @Test
    void ambiguousDebitLeavesPendingRowAndRethrows() {
        when(accounts.debit(from, amount)).thenThrow(new ResourceAccessException("Read timed out"));

        assertThatThrownBy(() -> orchestrator.execute(request(false))).isInstanceOf(ResourceAccessException.class);

        ArgumentCaptor<Transfer> saved = ArgumentCaptor.forClass(Transfer.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(TransferStatus.PENDING);
        verify(repository, never()).deleteById(any());
        verify(accounts, never()).credit(any(), any());
        verifyNoInteractions(publisher);
        assertThat(meters.counter("bankfake.transfers.debit.ambiguous").count()).isEqualTo(1);
    }

    @Test
    void sameAccountReturns422() {
        TransferRequest same = new TransferRequest(from, from, amount, false);

        assertThatThrownBy(() -> orchestrator.execute(same)).isInstanceOf(BusinessRuleException.class);

        verifyNoInteractions(accounts, fraud, bank, publisher);
    }

    @Test
    void unknownAccountReturns404NoEvent() {
        when(accounts.get(to)).thenThrow(new NotFoundException("Conta não encontrada"));

        assertThatThrownBy(() -> orchestrator.execute(request(false))).isInstanceOf(NotFoundException.class);

        verifyNoInteractions(publisher, fraud, bank);
        verify(accounts, never()).debit(any(), any());
    }

    @Test
    void amountZeroNegativeOrThreeDecimalsReturns400() {
        for (String bad : new String[] {"0", "0.00", "-5.00", "1.005"}) {
            TransferRequest r = new TransferRequest(from, to, new BigDecimal(bad), false);
            assertThatThrownBy(() -> orchestrator.execute(r)).as(bad).isInstanceOf(ConstraintViolationException.class);
        }
        TransferRequest nullAmount = new TransferRequest(from, to, null, false);
        assertThatThrownBy(() -> orchestrator.execute(nullAmount)).isInstanceOf(ConstraintViolationException.class);

        verifyNoInteractions(accounts, fraud, bank, publisher);
    }

    @Test
    void creditFailureCompensatesAndBalanceUnchanged() {
        when(accounts.credit(eq(to), any())).thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        TransferResult result = orchestrator.execute(request(false));

        assertThat(result.status()).isEqualTo(TransferStatus.FAILED);
        InOrder order = inOrder(accounts);
        order.verify(accounts).debit(from, amount);
        order.verify(accounts).credit(to, amount);
        order.verify(accounts).credit(from, amount); // devolução na origem: saldo líquido inalterado
        assertThat(publishedEvent().type()).isEqualTo("FAILED");
        assertThat(count("failed")).isEqualTo(1);
    }

    @Test
    void insufficientBalanceOnInterbankFailsBeforeFraudAndBank() {
        when(accounts.get(from)).thenReturn(new AccountDto(from, "u", new BigDecimal("99.99")));

        assertThatThrownBy(() -> orchestrator.execute(request(true))).isInstanceOf(BusinessRuleException.class);

        verifyNoInteractions(bank, fraud, publisher);
        verify(accounts, never()).debit(any(), any());
    }

    @Test
    void failedCompensationIncrementsCounterAndStillFails() {
        when(accounts.credit(any(), any())).thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        TransferResult result = orchestrator.execute(request(false));

        assertThat(result.status()).isEqualTo(TransferStatus.FAILED);
        assertThat(meters.counter("bankfake.transfers.compensation.failed").count()).isEqualTo(1);
        assertThat(publishedEvent().type()).isEqualTo("FAILED");
    }

    @Test
    void ambiguousCreditTimeoutDoesNotCompensate() {
        when(accounts.credit(eq(to), any())).thenThrow(new ResourceAccessException("Read timed out"));

        TransferResult result = orchestrator.execute(request(false));

        assertThat(result.status()).isEqualTo(TransferStatus.FAILED);
        verify(accounts, never()).credit(eq(from), any());
        assertThat(meters.counter("bankfake.transfers.compensation.failed").count()).isEqualTo(1);
        assertThat(publishedEvent().type()).isEqualTo("FAILED");
    }

    @Test
    void fraudCallIsRetriedButDebitIsNot() {
        WireMockServer wm = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        wm.start();
        try {
            wm.stubFor(post(urlPathMatching("/fraud/check")).willReturn(aResponse().withStatus(500)));
            wm.stubFor(post(urlPathMatching("/accounts/.*/debit")).willReturn(aResponse().withStatus(500)));
            String url = "http://localhost:" + wm.port();

            try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ClientsOnlyConfig.class)
                    .web(WebApplicationType.NONE)
                    .properties("spring.main.banner-mode=off")
                    // argumentos de linha de comando: .properties() tem a menor precedência e perderia para o application.yml
                    .run("--bankfake.clients.fraud.url=" + url, "--bankfake.clients.account.url=" + url)) {
                FraudClient realFraud = ctx.getBean(FraudClient.class);
                AccountClient realAccounts = ctx.getBean(AccountClient.class);

                assertThatThrownBy(() -> realFraud.check(from, amount)).isInstanceOf(RuntimeException.class);
                wm.verify(3, postRequestedFor(urlPathMatching("/fraud/check")));

                assertThatThrownBy(() -> realAccounts.debit(from, amount)).isInstanceOf(RuntimeException.class);
                wm.verify(1, postRequestedFor(urlPathMatching("/accounts/.*/debit")));
            }
        } finally {
            wm.stop();
        }
    }

    @Test
    void liteProfileSkipsFraudBankAndKafka() {
        TransferOrchestrator lite =
                new TransferOrchestrator(accounts, fraud, bank, repository, publisher, meters, "lite");

        TransferResult result = lite.execute(request(true));

        assertThat(result.status()).isEqualTo(TransferStatus.COMPLETED);
        verifyNoInteractions(fraud, bank, publisher);
        verify(accounts).debit(from, amount);
        verify(accounts).credit(to, amount);
    }

    /** Contexto mínimo (sem banco/Kafka) só para o AOP do Resilience4j agir sobre os clientes reais. */
    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, FlywayAutoConfiguration.class, KafkaAutoConfiguration.class})
    @Import({FraudClient.class, AccountClient.class})
    static class ClientsOnlyConfig {
    }
}
