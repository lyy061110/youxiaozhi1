package com.youxiaozhi.common;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 不支持的 Content-Type → 40000（此前落进 50000 兜底）。
 * 纯 MockMvc standalone，不依赖 Spring 上下文与数据库。
 */
class MediaTypeErrorHandlerTest {

    private MockMvc mvc;

    @RestController
    static class ProbeController {

        @PostMapping(value = "/probe/json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public ApiResponse<Map<String, Object>> json(@RequestBody Map<String, Object> body) {
            return ApiResponse.ok(body);
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("POST 到 JSON 接口但 Content-Type 为 text/plain → HTTP 400 + code 40000")
    void unsupportedContentTypeShouldReturn40000() throws Exception {
        mvc.perform(post("/probe/json")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("hello"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("不支持的 Content-Type"));
    }

    @Test
    @DisplayName("正常 JSON Content-Type 请求不受影响")
    void jsonContentTypeShouldStillWork() throws Exception {
        mvc.perform(post("/probe/json")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"a\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.a").value(1));
    }
}
