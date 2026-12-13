package com.bankfake.ops.fault;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bankfake.ops.store.ActiveFaultRepository;
import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import({FakeHandlersConfig.class, StubRecoveryConfig.class})
class FaultControllerTest {

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) throws IOException {
        var file = Files.createTempFile("ops-test-ctl", ".db");
        file.toFile().deleteOnExit();
        registry.add("ops.db-path", file::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired ActiveFaultRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void livenessProbeIsExposedForTheComposeHealthcheck() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void catalogListsDescriptors() throws Exception {
        mvc.perform(get("/api/faults/catalog"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='redis-down')].layer").value("CONTAINER"))
                .andExpect(jsonPath("$[?(@.id=='redis-down')].minProfile").value("lite"))
                .andExpect(jsonPath("$[?(@.id=='redis-down')].params[0].default").value("5"));
    }

    @Test
    void injectReturns201AndSecondIs409Problem() throws Exception {
        String body = "{\"faultId\":\"redis-down\",\"params\":{},\"durationSeconds\":30}";
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.faultId").value("redis-down"))
                .andExpect(jsonPath("$.state").value("ACTIVE"))
                .andExpect(jsonPath("$.recovery.checks").isEmpty());
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("conflita com redis-down ativa"));
        mvc.perform(get("/api/faults/active")).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void unknownFaultIs404() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON).content("{\"faultId\":\"nope\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void deleteReturns202() throws Exception {
        mvc.perform(post("/api/faults").contentType(MediaType.APPLICATION_JSON).content("{\"faultId\":\"redis-down\"}"))
                .andExpect(status().isCreated());
        String id = repository.findAll().get(0).getId();

        mvc.perform(delete("/api/faults/" + id)).andExpect(status().isAccepted());
        mvc.perform(delete("/api/faults")).andExpect(status().isAccepted());
        mvc.perform(delete("/api/faults/missing")).andExpect(status().isNotFound());
    }
}
