package com.youxiaozhi.controller;

import com.youxiaozhi.common.ApiResponse;
import com.youxiaozhi.common.AuditLogService;
import com.youxiaozhi.common.BizException;
import com.youxiaozhi.security.JwtService;
import com.youxiaozhi.security.LoginAttemptLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AuthController 登录逻辑纯单元测试（Mockito mock，不依赖 Spring 上下文与数据库）。
 * 覆盖：未知用户/密码错都 40100、禁用账号 40100、成功签发 token、限流 42900 后不再查库。
 */
class AuthControllerTest {

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    private JdbcTemplate jdbc;
    private JwtService jwtService;
    private AuditLogService auditLog;
    private LoginAttemptLimiter limiter;
    private AuthController controller;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        jwtService = mock(JwtService.class);
        auditLog = mock(AuditLogService.class);
        limiter = new LoginAttemptLimiter(5, 900);
        controller = new AuthController(jdbc, jwtService, auditLog, limiter);
    }

    private void stubUser(String username, String passwordHash, String role, int enabled) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 7L);
        row.put("username", username);
        row.put("password", passwordHash);
        row.put("nickname", "昵称");
        row.put("role", role);
        row.put("enabled", enabled);
        when(jdbc.queryForList(anyString(), eq(username))).thenReturn(List.of(row));
    }

    @Test
    @DisplayName("用户名不存在 → 40100（不区分用户不存在/密码错），并计入失败次数")
    void unknownUserShouldReturn40100AndCountFailure() {
        when(jdbc.queryForList(anyString(), eq("nobody"))).thenReturn(List.of());

        BizException ex = assertThrows(BizException.class,
                () -> controller.login(new AuthController.LoginRequest("nobody", "whatever")));
        assertEquals(40100, ex.getCode());
        assertEquals(1, limiter.failureCount("nobody"));
    }

    @Test
    @DisplayName("密码正确 → 200/code=0，签发 token 并清零失败计数")
    void correctPasswordShouldIssueToken() {
        stubUser("alice", ENCODER.encode("right-password"), "USER", 1);
        when(jwtService.issue(7L, "alice", "昵称", "USER")).thenReturn("token-123");
        when(jwtService.ttlSeconds()).thenReturn(7200L);

        ApiResponse<AuthController.LoginData> resp =
                controller.login(new AuthController.LoginRequest("alice", "right-password"));

        assertEquals(0, resp.code());
        assertEquals("token-123", resp.data().token());
        assertEquals(7200L, resp.data().expiresIn());
        assertEquals("alice", resp.data().user().username());
        assertEquals(0, limiter.failureCount("alice"));
    }

    @Test
    @DisplayName("密码错误 → 40100，计入失败次数且不签发 token")
    void wrongPasswordShouldReturn40100() {
        stubUser("alice", ENCODER.encode("right-password"), "USER", 1);

        BizException ex = assertThrows(BizException.class,
                () -> controller.login(new AuthController.LoginRequest("alice", "wrong-password")));
        assertEquals(40100, ex.getCode());
        assertEquals(1, limiter.failureCount("alice"));
        verify(jwtService, never()).issue(anyLong(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("账号被禁用（enabled=0）时即使密码正确也 40100")
    void disabledUserShouldReturn40100() {
        stubUser("alice", ENCODER.encode("right-password"), "USER", 0);

        BizException ex = assertThrows(BizException.class,
                () -> controller.login(new AuthController.LoginRequest("alice", "right-password")));
        assertEquals(40100, ex.getCode());
    }

    @Test
    @DisplayName("连续失败达到阈值后被限流 → 42900，且不再查询数据库")
    void blockedUserShouldReturn42900() {
        when(jdbc.queryForList(anyString(), eq("nobody"))).thenReturn(List.of());
        for (int i = 0; i < 5; i++) {
            assertThrows(BizException.class,
                    () -> controller.login(new AuthController.LoginRequest("nobody", "x")));
        }

        clearInvocations(jdbc);
        BizException ex = assertThrows(BizException.class,
                () -> controller.login(new AuthController.LoginRequest("nobody", "x")));
        assertEquals(42900, ex.getCode());
        verifyNoInteractions(jdbc);
    }
}
