package com.youxiaozhi.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 登录失败限流（契约错误码 42900 的实际落地）。
 *
 * <p>同一用户名在失败窗口内连续失败达到阈值后锁定一段时间，锁定期内的登录请求直接返回 42900，
 * 不再进入 BCrypt 校验；登录成功则清零该用户名的失败计数。状态仅保存在本机内存，
 * 重启即清空（课程演示级别的防暴力破解，不引入额外依赖）。</p>
 *
 * <p>线程安全：计数更新走 {@link ConcurrentMap#compute}，多线程并发登录不会漏计。</p>
 */
@Component
public class LoginAttemptLimiter {

    /** 条目数超过该阈值时顺手清理过期记录，避免长期运行内存无限增长。 */
    private static final int CLEANUP_THRESHOLD = 1024;

    private final int maxFailures;
    private final long windowSeconds;
    private final Clock clock;
    private final ConcurrentMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptLimiter(
            @Value("${youxiaozhi.security.login-max-failures:5}") int maxFailures,
            @Value("${youxiaozhi.security.login-window-seconds:900}") long windowSeconds) {
        this(maxFailures, windowSeconds, Clock.systemUTC());
    }

    /** 测试用构造器：可注入固定时钟。 */
    LoginAttemptLimiter(int maxFailures, long windowSeconds, Clock clock) {
        if (maxFailures < 1) {
            throw new IllegalArgumentException("youxiaozhi.security.login-max-failures 必须 >= 1");
        }
        if (windowSeconds < 1) {
            throw new IllegalArgumentException("youxiaozhi.security.login-window-seconds 必须 >= 1");
        }
        this.maxFailures = maxFailures;
        this.windowSeconds = windowSeconds;
        this.clock = clock;
    }

    /**
     * 当前用户是否处于锁定期内。
     *
     * @param key 归一化后的用户名（调用方负责 trim + 小写）
     */
    public boolean isBlocked(String key) {
        if (key == null || key.isBlank()) {
            return false;
        }
        Attempt attempt = attempts.get(key);
        if (attempt == null) {
            return false;
        }
        Instant now = clock.instant();
        if (attempt.blockedUntil() != null) {
            if (now.isBefore(attempt.blockedUntil())) {
                return true;
            }
            attempts.remove(key, attempt);
            return false;
        }
        if (now.isAfter(attempt.firstFailureAt().plusSeconds(windowSeconds))) {
            attempts.remove(key, attempt);
        }
        return false;
    }

    /**
     * 记录一次登录失败；失败次数达到阈值时写入锁定期。
     *
     * @param key 归一化后的用户名
     */
    public void recordFailure(String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        Instant now = clock.instant();
        attempts.compute(key, (k, old) -> {
            if (old != null && old.blockedUntil() != null && now.isBefore(old.blockedUntil())) {
                return old;
            }
            int failures = 0;
            Instant firstFailureAt = now;
            if (old != null && old.firstFailureAt() != null
                    && !now.isAfter(old.firstFailureAt().plusSeconds(windowSeconds))) {
                failures = old.failures();
                firstFailureAt = old.firstFailureAt();
            }
            failures++;
            Instant blockedUntil = failures >= maxFailures ? now.plusSeconds(windowSeconds) : null;
            return new Attempt(failures, firstFailureAt, blockedUntil);
        });
        if (attempts.size() > CLEANUP_THRESHOLD) {
            attempts.entrySet().removeIf(e -> e.getValue().isExpired(now, windowSeconds));
        }
    }

    /** 登录成功后清空该用户名的失败计数。 */
    public void reset(String key) {
        if (key != null) {
            attempts.remove(key);
        }
    }

    /** 当前窗口内的失败次数（测试与观测用）。 */
    public int failureCount(String key) {
        if (key == null) {
            return 0;
        }
        Attempt attempt = attempts.get(key);
        return attempt == null ? 0 : attempt.failures();
    }

    private record Attempt(int failures, Instant firstFailureAt, Instant blockedUntil) {

        boolean isExpired(Instant now, long windowSeconds) {
            if (blockedUntil != null) {
                return !now.isBefore(blockedUntil);
            }
            return !now.isBefore(firstFailureAt.plusSeconds(windowSeconds));
        }
    }
}
