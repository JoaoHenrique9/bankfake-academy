package com.bankfake.chaos;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = TestApp.class, properties = "bankfake.chaos.token=")
@AutoConfigureMockMvc
class BlankTokenTest {

    @Autowired MockMvc mvc;

    @Test
    void blankServerTokenRejectsEverything() throws Exception {
        mvc.perform(get("/chaos/state")).andExpect(status().isUnauthorized());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "")).andExpect(status().isUnauthorized());
        mvc.perform(get("/chaos/state").header("X-Chaos-Token", "qualquer")).andExpect(status().isUnauthorized());
    }
}
