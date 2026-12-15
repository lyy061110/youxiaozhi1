package com.youxiaozhi.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 登录失败限流（F01 安全加固）：同一用户名连续失败 5 次后，第 6 次返回 HTTP 429 + code 42900。
 *
 * <p>用例使用独立的探测用户名，避免内存限流状态影响其它测试类里的 seed 账号。</p>
 */
class LoginRateLimitTest extends ApiTestBase {

    /** 不存在的探测账号：连续错误登录不会触及 seed 数据，也不会污染其它用例。 */
    private static final String PROBE_USER = "ratelimit-probe-account";

    @Test
    @DisplayName("F01 连续 5 次登录失败后，第 6 次 → HTTP 429 + code 42900")
    void loginShouldBeRateLimitedAfterRepeatedFailures() throws Exception {
        String body = "{\"username\":\"" + PROBE_USER + "\",\"password\":\"wrong-password\"}";

        for (int i = 1; i <= 5; i++) {
            MvcResult attempt = mvc.perform(post("/api/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isUnauthorized())
                    .andReturn();
            assertErrorShape(parse(attempt), 40100);
        }

        MvcResult blocked = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andReturn();
        assertErrorShape(parse(blocked), 42900);
    }
}
