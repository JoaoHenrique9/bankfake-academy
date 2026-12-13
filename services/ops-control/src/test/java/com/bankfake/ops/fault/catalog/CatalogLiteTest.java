package com.bankfake.ops.fault.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.adapter.DockerGateway;
import com.bankfake.ops.adapter.PoisonPublisher;
import com.bankfake.ops.adapter.ToxiproxyClient;
import com.bankfake.ops.store.ActiveFaultRepository;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** O catálogo real servido pelo perfil lite: as falhas full-only vêm bloqueadas e serviços ausentes dão 409. */
@SpringBootTest(properties = {"ops.catalog.enabled=true", "bankfake.profile=lite"})
@AutoConfigureMockMvc
@org.springframework.context.annotation.Import(com.bankfake.ops.fault.StubRecoveryConfig.class)
class CatalogLiteTest {

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) throws IOException {
        var file = Files.createTempFile("ops-test-catalog-lite", ".db");
        file.toFile().deleteOnExit();
        registry.add("ops.db-path", file::toString);
    }

    @MockitoBean DockerGateway docker;
    @MockitoBean ToxiproxyClient toxiproxy;
    @MockitoBean ChaosAgentClient agent;
    @MockitoBean PoisonPublisher poison;

    @Autowired MockMvc mvc;
    @Autowired ActiveFaultRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void catalogMarksEveryFullOnlyFaultUnavailable() throws Exception {
        mvc.perform(get("/api/faults/catalog"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(22))
                .andExpect(jsonPath("$[?(@.minProfile=='full')].available").value(
                        org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(false))))
                .andExpect(jsonPath("$[?(@.minProfile=='full' && @.available==false)].unavailableReason").value(
                        org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("requer perfil completo"))))
                .andExpect(jsonPath("$[?(@.id=='kafka-down')].available").value(false))
                .andExpect(jsonPath("$[?(@.id=='database-down')].available").value(true))
                .andExpect(jsonPath("$[?(@.minProfile=='lite')].available").value(
                        org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is(true))));
    }

    @Test
    void injectingAFullOnlyFaultStillIs409() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"fraud-service-down\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("requer perfil completo"));
        assertThat(repository.count()).isZero();
    }

    @Test
    void endpointRuleOnAServiceNotRunningInLiteIs409AndNothingIsPersisted() throws Exception {
        String body = """
                {"service":"fraud-service","durationSeconds":60,
                 "rule":{"direction":"INBOUND","method":"POST","target":"/fraud/check","type":"STATUS",
                         "percent":50,"status":500,"latencyMs":0,"jitterMs":0}}""";
        mvc.perform(post("/api/endpoint-rules").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("o serviço fraud-service não roda no perfil lite (requer perfil completo)"));
        assertThat(repository.count()).isZero();
        verify(agent, never()).putRule(any(), any());
    }

    @Test
    void jvmFaultOnAServiceOutsideLiteIs409() throws Exception {
        // notification-failure é full-only; o guard de serviço vale também para o caminho do catálogo
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"faultId\":\"notification-failure\"}"))
                .andExpect(status().isConflict());
        verify(agent, never()).startJvm(any(), any(), any());
    }
}
