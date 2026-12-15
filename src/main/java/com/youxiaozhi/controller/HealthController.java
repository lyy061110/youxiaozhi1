package com.youxiaozhi.controller;

import com.youxiaozhi.common.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 公开健康检查（进程存活探针 / 部署脚本用）。
 *
 * <p>{@code GET /api/health} 已加入 {@code security.AuthFilter} 的公开路径表，无需登录；
 * 它只表示进程存活，不访问数据库与模型，因此不反映下游依赖状态。</p>
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    @GetMapping("/health")
    public ApiResponse<Map<String, String>> health() {
        return ApiResponse.ok(Map.of("status", "UP"));
    }
}
