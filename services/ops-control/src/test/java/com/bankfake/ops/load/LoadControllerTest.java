package com.bankfake.ops.load;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bankfake.ops.adapter.ChaosAgentClient;
import com.bankfake.ops.events.OpsEvents;
import com.bankfake.ops.fault.FaultErrorHandler;
import com.bankfake.ops.fault.ProfileGuard;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LoadControllerTest {

    MockMvc mvc = MockMvcBuilders.standaloneSetup(new LoadController(new LoadService(
                    new GatewayClient("http://localhost:1"), new BaseRules(mock(ChaosAgentClient.class)),
                    mock(OpsEvents.class), new ProfileGuard("lite", List.of(), List.of()))))
            .setControllerAdvice(new FaultErrorHandler()).build();

    private static String body(String mix, int rps) {
        return "{\"pattern\":\"CONSTANT\",\"rps\":" + rps + ",\"users\":5,\"durationSeconds\":30,\"mix\":" + mix + "}";
    }

    @Test
    void noLoadYetIs204AndStopIsIdempotent() throws Exception {
        mvc.perform(get("/api/load")).andExpect(status().isNoContent());
        mvc.perform(delete("/api/load")).andExpect(status().isAccepted());
    }

    @Test
    void errorsAreProblemJson() throws Exception {
        mvc.perform(post("/api/load").contentType(MediaType.APPLICATION_JSON).content(body("{\"balance\":1}", 0)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("rps deve estar entre 1 e 200"));
        mvc.perform(post("/api/load").contentType(MediaType.APPLICATION_JSON).content(body("{\"statement\":1}", 5)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString("requer perfil completo")));
        mvc.perform(post("/api/load").contentType(MediaType.APPLICATION_JSON).content(body("{\"balance\":1}", 5)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.title").value("A carga não começou"));
    }
}
