package com.youxiaozhi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import com.youxiaozhi.config.YouXiaoZhiProperties;

@SpringBootApplication
@EnableConfigurationProperties(YouXiaoZhiProperties.class)
public class YouXiaoZhiApplication {

    /** CLI 选项：命中任一即以非 web 模式启动（避免 starter-web 常驻占用 8080、破坏现有 CLI）。 */
    private static final String[] CLI_OPTIONS = {
            "stats", "ingest", "ask", "search", "search-vector",
            "search-keyword", "import-docs", "import-corpus", "stats-corpus",
            "corpus-dir", "only", "limit", "reset"
    };

    public static void main(String[] args) {
        if (isCliInvocation(args)) {
            new SpringApplicationBuilder(YouXiaoZhiApplication.class)
                    .web(WebApplicationType.NONE)
                    .run(args);
        } else {
            SpringApplication.run(YouXiaoZhiApplication.class, args);
        }
    }

    static boolean isCliInvocation(String[] args) {
        for (String arg : args) {
            if (arg == null) {
                continue;
            }
            String name = arg.startsWith("--") ? arg.substring(2) : arg;
            int eq = name.indexOf('=');
            if (eq >= 0) {
                name = name.substring(0, eq);
            }
            for (String option : CLI_OPTIONS) {
                if (option.equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }
}
