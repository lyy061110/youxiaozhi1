package com.youxiaozhi.controller;

import com.youxiaozhi.common.ApiResponse;
import com.youxiaozhi.common.AuditLogService;
import com.youxiaozhi.common.AuthContext;
import com.youxiaozhi.common.BizException;
import com.youxiaozhi.security.JwtService;
import com.youxiaozhi.security.LoginAttemptLimiter;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 认证端点（契约 F01/F13）：
 * <ul>
 *   <li>POST /api/auth/login —— 公开；BCrypt 校验；成功签发 JWT 并写 operation_log(action=LOGIN)；
 *       失败一律 40100（不区分用户不存在/密码错）；同一用户名连续失败达到阈值后锁定一段时间，
 *       锁定期内返回 42900（契约错误码「限流」）</li>
 *   <li>GET /api/auth/me —— 登录即可（5 角色）</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/auth")
@Validated
public class AuthController {

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    /**
     * 未知用户名 / 密码哈希缺失时用于占位的一次性 BCrypt 哈希：
     * 保证「用户不存在」与「密码错误」两条路径都执行一次同等开销的 BCrypt 匹配，
     * 避免通过响应时间差异枚举用户名。
     */
    private static final String DUMMY_HASH = ENCODER.encode("youxiaozhi-dummy-password");

    private final JdbcTemplate jdbc;
    private final JwtService jwtService;
    private final AuditLogService auditLog;
    private final LoginAttemptLimiter loginLimiter;

    public AuthController(JdbcTemplate jdbc, JwtService jwtService, AuditLogService auditLog,
                          LoginAttemptLimiter loginLimiter) {
        this.jdbc = jdbc;
        this.jwtService = jwtService;
        this.auditLog = auditLog;
        this.loginLimiter = loginLimiter;
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record UserView(Long id, String username, String nickname, String role) {
    }

    public record LoginData(String token, long expiresIn, UserView user) {
    }

    @PostMapping("/login")
    public ApiResponse<LoginData> login(@Validated @RequestBody LoginRequest request) {
        String limiterKey = request.username().trim().toLowerCase(Locale.ROOT);
        if (loginLimiter.isBlocked(limiterKey)) {
            throw new BizException(42900, "登录失败次数过多，请稍后再试");
        }

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, username, password, nickname, role, enabled FROM sys_user WHERE username = ?",
                request.username().trim());
        Map<String, Object> row = rows.isEmpty() ? null : rows.get(0);
        String storedHash = row == null ? null : (String) row.get("password");
        // 未知用户名 / 哈希缺失时也执行一次 BCrypt 匹配，使「用户不存在」与「密码错误」耗时相近
        boolean passwordMatches = ENCODER.matches(request.password(),
                storedHash == null || storedHash.isBlank() ? DUMMY_HASH : storedHash);
        boolean ok = row != null
                && Integer.valueOf(1).equals(asInt(row.get("enabled")))
                && passwordMatches;
        if (!ok) {
            loginLimiter.recordFailure(limiterKey);
            throw new BizException(40100, "用户名或密码错误");
        }
        loginLimiter.reset(limiterKey);

        long id = ((Number) row.get("id")).longValue();
        String username = (String) row.get("username");
        String nickname = row.get("nickname") == null ? username : (String) row.get("nickname");
        String role = (String) row.get("role");

        String token = jwtService.issue(id, username, nickname, role);
        auditLog.log(id, username, "LOGIN", "sys_user", String.valueOf(id), "登录成功");

        return ApiResponse.ok(new LoginData(token, jwtService.ttlSeconds(),
                new UserView(id, username, nickname, role)));
    }

    @GetMapping("/me")
    public ApiResponse<UserView> me() {
        AuthContext.User current = AuthContext.requireUser();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, username, nickname, role, enabled FROM sys_user WHERE id = ?",
                current.id());
        if (rows.isEmpty() || !Integer.valueOf(1).equals(asInt(rows.get(0).get("enabled")))) {
            throw new BizException(40100, "未登录或凭证过期");
        }
        Map<String, Object> row = rows.get(0);
        return ApiResponse.ok(new UserView(
                ((Number) row.get("id")).longValue(),
                (String) row.get("username"),
                row.get("nickname") == null ? current.username() : (String) row.get("nickname"),
                (String) row.get("role")));
    }

    private static Integer asInt(Object value) {
        return value instanceof Number n ? n.intValue() : null;
    }
}
