package com.youxiaozhi.security;

import com.youxiaozhi.common.ApiResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CORS 配置（@WebMvcTest，不依赖数据库）：白名单来源放行、通配模式生效、未授权来源被拒。
 */
@WebMvcTest(controllers = CorsConfigTest.ProbeController.class)
@Import(SecurityWebConfig.class)
@TestPropertySource(properties = "youxiaozhi.cors.allowed-origins=http://localhost:5173, http://127.0.0.1:*")
class CorsConfigTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private JwtService jwtService;

    @RestController
    public static class ProbeController {

        @GetMapping("/api/probe")
        public ApiResponse<String> probe() {
            return ApiResponse.ok("pong");
        }

        @GetMapping("/outside")
        public ApiResponse<String> outside() {
            return ApiResponse.ok("pong");
        }
    }

    @Test
    @DisplayName("白名单来源的 OPTIONS 预检返回 Access-Control-Allow-Origin")
    void preflightFromAllowedOriginShouldSucceed() throws Exception {
        mvc.perform(options("/api/probe")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization, Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
    }

    @Test
    @DisplayName("通配模式 http://127.0.0.1:* 匹配任意端口")
    void wildcardOriginPatternShouldMatch() throws Exception {
        mvc.perform(options("/api/probe")
                        .header("Origin", "http://127.0.0.1:3000")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://127.0.0.1:3000"));
    }

    @Test
    @DisplayName("未在白名单的来源被拒绝")
    void originOutsideWhitelistShouldBeRejected() throws Exception {
        mvc.perform(options("/api/probe")
                        .header("Origin", "http://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("CORS 只作用于 /api/**：非 /api 路径的跨域请求不会附带 Allow-Origin")
    void nonApiPathShouldNotGetCorsHeaders() throws Exception {
        // /outside 不在 /api/** 下（也不在 AuthFilter 放行名单里）→ 401，且没有任何 CORS 响应头
        mvc.perform(get("/outside").header("Origin", "http://localhost:5173"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    @DisplayName("parseOrigins：逗号分隔、去空白、去空项；空配置返回空数组")
    void parseOriginsShouldTrimAndDropBlanks() {
        assertArrayEquals(new String[]{"http://a", "http://b"}, SecurityWebConfig.parseOrigins(" http://a , ,http://b "));
        assertEquals(0, SecurityWebConfig.parseOrigins(null).length);
        assertEquals(0, SecurityWebConfig.parseOrigins("   ").length);
    }
}
