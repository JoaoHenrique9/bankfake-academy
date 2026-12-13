package com.bankfake.ops.fault.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.EndpointRule;
import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.adapter.ToxiproxyClient;
import com.bankfake.ops.fault.FaultService;
import com.bankfake.ops.store.ActiveFaultRepository;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Contexto completo com o catálogo real e adaptadores falsos: fiação, 22 itens e POST /api/endpoint-rules. */
@SpringBootTest(properties = "ops.catalog.enabled=true")
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import(com.bankfake.ops.fault.StubRecoveryConfig.class)
class CatalogWiringTest {

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) throws IOException {
        var file = Files.createTempFile("ops-test-catalog", ".db");
        file.toFile().deleteOnExit();
        registry.add("ops.db-path", file::toString);
    }

    @MockitoBean DockerGateway docker;
    @MockitoBean ToxiproxyClient toxiproxy;
    @MockitoBean ChaosAgentClient agent;
    @MockitoBean PoisonPublisher poison;

    @Autowired MockMvc mvc;
    @Autowired FaultService service;
    @Autowired ActiveFaultRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void catalogEndpointListsExactly22() throws Exception {
        mvc.perform(get("/api/faults/catalog"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(22));
    }

    @Test
    void customEndpointRuleGeneratesIdAndConflictsOnSameTarget() throws Exception {
        String body = """
                {"service":"transfer-service","durationSeconds":60,
                 "rule":{"direction":"INBOUND","method":"POST","target":"/transfers","type":"STATUS",
                         "percent":50,"status":502,"latencyMs":0,"jitterMs":0}}""";
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.faultId").value("custom-endpoint"))
                .andExpect(jsonPath("$.state").value("ACTIVE"));
        ArgumentCaptor<EndpointRule> rule = ArgumentCaptor.forClass(EndpointRule.class);
        verify(agent).putRule(org.mockito.ArgumentMatchers.eq("transfer-service"), rule.capture());
        assertThat(rule.getValue().id()).startsWith("custom-");

        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("conflita com custom-endpoint ativa"));
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"http-500\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("conflita com custom-endpoint ativa"));
    }

    @Test
    void customEndpointRuleWithoutTargetIs400() throws Exception {
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"service\":\"transfer-service\",\"rule\":{\"direction\":\"INBOUND\",\"type\":\"STATUS\"}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void circuitBreakerThenRetryStormIs409() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"circuit-breaker-open\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"retry-storm\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("conflita com circuit-breaker-open ativa"));
    }

    @Test
    void customEndpointIsNotInjectableThroughPublicApi() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"custom-endpoint\"}"))
                .andExpect(status().isNotFound());
        assertThat(repository.count()).isZero();
    }

    @Test
    void durationIsPersistedAsReservedParam() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"dlq-growth\",\"durationSeconds\":120}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.params._durationSeconds").value("120"));
    }

    @Test
    void dlqGrowthCountOutOfRangeIs400AndPersistsNothing() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"dlq-growth\",\"params\":{\"count\":\"5000\"}}"))
                .andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
    }

    @Test
    void endpointRuleRejectsReservedIdAndBadPercent() throws Exception {
        String base = "{\"service\":\"transfer-service\",\"rule\":{\"id\":\"%s\",\"direction\":\"INBOUND\","
                + "\"target\":\"/x\",\"type\":\"STATUS\",\"percent\":%d,\"status\":500}}";
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted("catalog-http-500", 50)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted("mine", 101)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON)
                        .content(base.formatted("../jvm/deadlock", 50)))
                .andExpect(status().isBadRequest());
        assertThat(repository.count()).isZero();
    }
}
