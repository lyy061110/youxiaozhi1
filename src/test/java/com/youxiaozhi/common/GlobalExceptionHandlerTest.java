package com.youxiaozhi.common;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 全局异常处理器（纯 MockMvc standalone，不依赖 Spring 上下文与数据库）：
 * 参数类错误返回 40000，且响应 message 不回显内部异常细节。
 */
class GlobalExceptionHandlerTest {

    private MockMvc mvc;

    @RestController
    static class ProbeController {

        @PostMapping("/probe/body")
        public ApiResponse<Map<String, Object>> body(@RequestBody Map<String, Object> body) {
            return ApiResponse.ok(body);
        }

        @GetMapping("/probe/number")
        public ApiResponse<Integer> number(@RequestParam("n") int n) {
            return ApiResponse.ok(n);
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("请求体非法 JSON → 400 + 40000，message 为固定文案，不回显 Jackson 细节")
    void unreadableBodyShouldNotLeakInternalDetails() throws Exception {
        mvc.perform(post("/probe/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"broken\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("请求体格式错误"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    @DisplayName("查询参数类型不匹配 → 400 + 40000，message 只含参数名")
    void typeMismatchShouldOnlyExposeParameterName() throws Exception {
        mvc.perform(get("/probe/number").param("n", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("参数格式错误：n"));
    }

    @Test
    @DisplayName("请求方法不支持 → 400 + 40000，固定文案")
    void methodNotSupportedShouldReturnFixedMessage() throws Exception {
        mvc.perform(post("/probe/number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("请求方法不支持"));
    }
}
