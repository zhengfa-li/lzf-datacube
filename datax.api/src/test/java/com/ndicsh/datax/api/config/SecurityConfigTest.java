package com.ndicsh.datax.api.config;

import com.ndicsh.datax.api.controller.AuthController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = SecurityConfigTest.Web.class, initializers = ConfigDataApplicationContextInitializer.class)
@TestPropertySource(properties = {"DATAX_ADMIN_USER=admin", "DATAX_ADMIN_PASSWORD=admin"})
class SecurityConfigTest {
    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, JacksonAutoConfiguration.class, AuthController.class, Probe.class})
    static class Web {
    }

    @RestController
    static class Probe {
        @GetMapping({"/api/health", "/api/projects"})
        String probe() {
            return "ok";
        }
    }

    @Autowired
    private ObjectMapper json;
    private MockMvc mvc;
    private MockHttpSession session;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired FilterChainProxy filters) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(filters).build();
        session = new MockHttpSession(context.getServletContext());
    }

    private String current(String username) throws Exception {
        var result = mvc.perform(get("/api/auth/current").session(session)).andExpect(status().isOk()).andReturn();
        var data = json.readTree(result.getResponse().getContentAsByteArray()).path("data");
        assertThat(data.path("username").stringValue(null)).isEqualTo(username);
        return data.path("csrfToken").stringValue();
    }

    @Test
    void protectsBusinessEndpointsAndRejectsBadCredentials() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk());
        mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").session(session).param("username", "admin")
                .param("password", "admin")).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/login").session(session).header("X-CSRF-TOKEN", current(null))
                .param("username", "admin").param("password", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/projects").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void loginRefreshesCsrfAndLogoutInvalidatesSession() throws Exception {
        String initial = current(null);
        mvc.perform(post("/api/auth/login").session(session).header("X-CSRF-TOKEN", initial)
                .param("username", "admin").param("password", "admin")).andExpect(status().isOk());
        mvc.perform(get("/api/projects").session(session)).andExpect(status().isOk());
        String token = current("admin");
        mvc.perform(post("/api/auth/logout").session(session).header("X-CSRF-TOKEN", initial))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").session(session).header("X-CSRF-TOKEN", token))
                .andExpect(status().isOk());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/projects")).andExpect(status().isUnauthorized());
    }
}
