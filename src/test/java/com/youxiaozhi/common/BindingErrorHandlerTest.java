package com.youxiaozhi.common;

import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 缺少必填参数 / 约束校验失败 → 40000（不再落进 50000 系统错误兜底）。
 * 纯 MockMvc standalone + 直接调用 handler，不依赖 Spring 上下文与数据库。
 */
class BindingErrorHandlerTest {

    private MockMvc mvc;

    @RestController
    static class ProbeController {

        @GetMapping("/probe/required")
        public ApiResponse<Integer> required(@RequestParam("n") int n) {
            return ApiResponse.ok(n);
        }

        @PostMapping(value = "/probe/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        public ApiResponse<Map<String, Object>> upload(@RequestParam("file") MultipartFile file) {
            return ApiResponse.ok(Map.of("size", file.getSize()));
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("缺少必填查询参数 → HTTP 400 + code 40000")
    void missingRequestParamShouldReturn40000() throws Exception {
        mvc.perform(get("/probe/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("缺少必填参数"));
    }

    @Test
    @DisplayName("multipart 缺少 file 字段 → HTTP 400 + code 40000")
    void missingMultipartPartShouldReturn40000() throws Exception {
        mvc.perform(multipart("/probe/upload"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("缺少必填参数"));
    }

    @Test
    @DisplayName("ConstraintViolationException → HTTP 400 + code 40000（直接调用 handler）")
    void constraintViolationShouldReturn40000() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/probe/constrained");

        var response = handler.handleConstraintViolation(
                new ConstraintViolationException("name 长度必须 <= 3", java.util.Set.of()), request);

        assertEquals(400, response.getStatusCode().value());
        assertEquals(40000, response.getBody().code());
        assertEquals("参数校验失败", response.getBody().message());
    }
}
