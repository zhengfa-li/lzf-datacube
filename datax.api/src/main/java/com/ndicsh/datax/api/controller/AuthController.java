package com.ndicsh.datax.api.controller;

import com.ndicsh.datax.api.dto.Result;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/** 登录及退出由过滤器处理，登录前后在此获取当前会话对应的 CSRF 令牌。 */
@RestController
public class AuthController {
    public record Session(String username, String csrfToken) {
    }

    @GetMapping("/api/auth/current")
    public Result<Session> current(Principal user, CsrfToken csrf) {
        return Result.ok(new Session(user == null ? null : user.getName(), csrf.getToken()));
    }
}
