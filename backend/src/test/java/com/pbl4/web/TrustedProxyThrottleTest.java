package com.pbl4.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** With {@code app.trust-proxy=true} the first X-Forwarded-For entry identifies the client. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "app.trust-proxy=true")
@AutoConfigureMockMvc
class TrustedProxyThrottleTest {
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String path = Files.createTempDirectory("pbl4-proxy-").resolve("proxy.db").toString();
        registry.add("app.database", () -> path);
    }

    @Autowired MockMvc mvc;

    private int register(String name, String forwardedFor) throws Exception {
        return mvc.perform(post("/api/auth/register").header("X-Forwarded-For", forwardedFor)
                .contentType("application/json")
                .content("{\"username\":\"" + name + "\",\"displayName\":\"Proxy\",\"password\":\"Strong!23\"}"))
            .andReturn().getResponse().getStatus();
    }

    @Test
    void throttleKeysOnForwardedClientAddress() throws Exception {
        for (int i = 0; i < 5; i++) {
            org.junit.jupiter.api.Assertions.assertEquals(201, register("proxy" + i, "203.0.113.7, 10.0.0.1"));
        }
        org.junit.jupiter.api.Assertions.assertEquals(429, register("proxy5", "203.0.113.7"));
        org.junit.jupiter.api.Assertions.assertEquals(201, register("proxy6", "203.0.113.8"));
    }
}
