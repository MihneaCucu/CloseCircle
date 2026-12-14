package com.closecircle.api.simulator;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.closecircle.api.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** With the default settings, as in production, the simulator routes do not exist. */
class SimulatorDisabledTest extends PostgresIntegrationTest {

    @Test
    void theRoutesDoNotExistUnlessTheSimulatorIsEnabled() throws Exception {
        TestUser owner = registerUser("Owner");

        mvc.perform(post("/api/v1/admin/simulator/scenarios").header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/admin/simulator/scenarios").param("groupId", UUID.randomUUID().toString())
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/admin/simulator/scenarios/" + UUID.randomUUID() + "/stop")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
    }
}
