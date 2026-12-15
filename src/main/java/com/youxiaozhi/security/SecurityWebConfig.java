package com.youxiaozhi.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * 注册 {@link RoleInterceptor}（@RequireRoles 第二道防线）+ 可配置的 /api/** CORS。
 *
 * <p>CORS 默认关闭；设置 {@code youxiaozhi.cors.allowed-origins}（逗号分隔，支持
 * {@code http://localhost:*} 这类模式）后浏览器端可直接跨端口调用后端，
 * 无需再依赖前端 dev 代理。</p>
 */
@Configuration
public class SecurityWebConfig implements WebMvcConfigurer {

    private final String allowedOrigins;

    public SecurityWebConfig(@Value("${youxiaozhi.cors.allowed-origins:}") String allowedOrigins) {
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new RoleInterceptor()).addPathPatterns("/api/**");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        String[] origins = parseOrigins(allowedOrigins);
        if (origins.length == 0) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type")
                .exposedHeaders("X-Trace-Id")
                .allowCredentials(false)
                .maxAge(3600);
    }

    /** 逗号分隔 → 去空白、去空项的数组；空配置返回空数组（即不开启 CORS）。 */
    static String[] parseOrigins(String raw) {
        if (raw == null || raw.isBlank()) {
            return new String[0];
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toArray(String[]::new);
    }
}
