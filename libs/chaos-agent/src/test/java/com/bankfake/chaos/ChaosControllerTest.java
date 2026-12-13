package com.bankfake.chaos;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = TestApp.class, properties = "bankfake.chaos.token=segredo")
@AutoConfigureMockMvc
class ChaosControllerTest {

    private static final String RULE = """
            {"id":"r1","direction":"INBOUND","method":"POST","target":"/transfers","type":"STATUS",
             "percent":100,"status":503,"latencyMs":0,"jitterMs":0,"expiresAt":null}""";

    @Autowired MockMvc mvc;
    @Autowired RuleRegistry registry;
    @Autowired TestApp.FakeJvmFault jvm;

    @BeforeEach
    void reset() {
        registry.clear();
        jvm.stop();
    }

    @Test
    void nonCanonicalChaosPathsStillRequireToken() throws Exception {
        for (String path : new String[] {"/chaos;x=1/state", "//chaos/state", "/chaos/state/", "/chaos/;x=1/state"}) {
            // setRequestURI evita que o MockMvc interprete "//chaos" como autoridade da URL
            mvc.perform(get("/").with(r -> {
                r.setRequestURI(path);
                return r;
            })).andExpect(status().isUnauthorized());
            mvc.perform(get("/").header("X-Chaos-Token", "errado").with(r -> {
                r.setRequestURI(path);
                return r;
            })).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void rejectsMissingOrWrongToken() throws Exception {
        mvc.perform(get("/chaos/state")).andExpect(status().isUnauthorized());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "errado")).andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo")).andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.length()").value(0));
    }

    @Test
    void putIsIdempotent() throws Exception {
        for (int i = 0; i < 2; i++) {
            mvc.perform(put("/chaos/rules/r1").header("X-Chaos-Token", "segredo")
                    .contentType(MediaType.APPLICATION_JSON).content(RULE)).andExpect(status().isNoContent());
        }
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo"))
                .andExpect(jsonPath("$.rules.length()").value(1))
                .andExpect(jsonPath("$.rules[0].id").value("r1"));
        mvc.perform(delete("/chaos/rules/r1").header("X-Chaos-Token", "segredo")).andExpect(status().isNoContent());
        mvc.perform(delete("/chaos/rules/r1").header("X-Chaos-Token", "segredo")).andExpect(status().isNoContent());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo"))
                .andExpect(jsonPath("$.rules.length()").value(0));
    }

    @Test
    void invalidRuleIsRejected() throws Exception {
        mvc.perform(put("/chaos/rules/r1").header("X-Chaos-Token", "segredo")
                .contentType(MediaType.APPLICATION_JSON)
                .content(RULE.replace("\"percent\":100", "\"percent\":101")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void jvmFaultsAreDiscoveredListedAndStopped() throws Exception {
        mvc.perform(post("/chaos/jvm/memory-leak").header("X-Chaos-Token", "segredo")
                .contentType(MediaType.APPLICATION_JSON).content("{\"mb\":\"1\"}")).andExpect(status().isNoContent());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo"))
                .andExpect(jsonPath("$.jvm.memory-leak.mb").value("1"));
        mvc.perform(delete("/chaos/jvm/memory-leak").header("X-Chaos-Token", "segredo"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo"))
                .andExpect(jsonPath("$.jvm.memory-leak").doesNotExist());
    }

    @Test
    void unknownJvmKindIs404() throws Exception {
        mvc.perform(post("/chaos/jvm/nada").header("X-Chaos-Token", "segredo")).andExpect(status().isNotFound());
        mvc.perform(delete("/chaos/jvm/nada").header("X-Chaos-Token", "segredo")).andExpect(status().isNotFound());
    }

    @Test
    void deleteChaosResetsRulesAndJvm() throws Exception {
        mvc.perform(put("/chaos/rules/r1").header("X-Chaos-Token", "segredo")
                .contentType(MediaType.APPLICATION_JSON).content(RULE));
        mvc.perform(post("/chaos/jvm/memory-leak").header("X-Chaos-Token", "segredo"));
        mvc.perform(delete("/chaos").header("X-Chaos-Token", "segredo")).andExpect(status().isNoContent());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "segredo"))
                .andExpect(jsonPath("$.rules.length()").value(0))
                .andExpect(jsonPath("$.jvm.length()").value(0));
    }

    @Test
    void activeRuleAffectsRealRequestsThroughTheFilterChain() throws Exception {
        mvc.perform(put("/chaos/rules/r1").header("X-Chaos-Token", "segredo")
                .contentType(MediaType.APPLICATION_JSON).content(RULE));
        mvc.perform(post("/transfers")).andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        mvc.perform(get("/transfers/x")).andExpect(status().isOk());
    }
}
