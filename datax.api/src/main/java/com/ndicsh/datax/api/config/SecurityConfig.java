package com.ndicsh.datax.api.config;

import com.ndicsh.datax.api.dto.Result;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 单账号会话认证。保留 Spring Security 的 CSRF、会话固定攻击防护和退出清理。 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    private final ObjectMapper json;

    public SecurityConfig(ObjectMapper json) {
        this.json = json;
    }

    @Bean
    UserDetailsService admin(@Value("${datax.admin.username}") String username,
                             @Value("${datax.admin.password}") String password) {
        Assert.hasText(username, "管理员账号不能为空");
        Assert.hasText(password, "管理员密码不能为空");
        String encoded = "{bcrypt}" + new BCryptPasswordEncoder().encode(password);
        return new InMemoryUserDetailsManager(new User(username, encoded, List.of()));
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http) {
        return http
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/health", "/api/auth/current").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form.loginPage("/api/auth/login")
                        .successHandler((req, res, user) -> reply(res, 200, "登录成功"))
                        .failureHandler((req, res, ex) -> reply(res, 401, "账号或密码错误")))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .deleteCookies("DATAX_SESSION")
                        .logoutSuccessHandler((req, res, user) -> reply(res, 200, "已退出")))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) -> reply(res, 401, "请先登录"))
                        .accessDeniedHandler((req, res, ex) -> reply(res, 403, "请求校验失败，请刷新后重试")))
                .build();
    }

    private void reply(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8);
        json.writeValue(response.getWriter(), new Result<>(status == 200 ? 0 : status, message, null));
    }
}
