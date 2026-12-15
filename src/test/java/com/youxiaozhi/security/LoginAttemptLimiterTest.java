package com.youxiaozhi.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 登录失败限流器（纯单元测试，不依赖 Spring 上下文与数据库）。 */
class LoginAttemptLimiterTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @Test
    @DisplayName("连续失败达到阈值后被锁定，未达阈值不锁定")
    void blocksAfterThreshold() {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(5, 900, new MutableClock(T0));

        for (int i = 1; i <= 4; i++) {
            assertFalse(limiter.isBlocked("user01"), "第 " + i + " 次失败前不应锁定");
            limiter.recordFailure("user01");
        }
        assertFalse(limiter.isBlocked("user01"), "未达阈值不应锁定");
        assertEquals(4, limiter.failureCount("user01"));

        limiter.recordFailure("user01");
        assertTrue(limiter.isBlocked("user01"), "达到阈值后应锁定");
        assertEquals(5, limiter.failureCount("user01"));
    }

    @Test
    @DisplayName("锁定期内重复记录失败不会延长或重复计数")
    void recordFailureWhileBlockedIsNoop() {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(3, 60, new MutableClock(T0));
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        assertTrue(limiter.isBlocked("u"));

        limiter.recordFailure("u");
        assertEquals(3, limiter.failureCount("u"));
    }

    @Test
    @DisplayName("锁定期满后自动解除，并允许重新计数")
    void unlocksAfterLockWindow() {
        MutableClock clock = new MutableClock(T0);
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(3, 60, clock);
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        assertTrue(limiter.isBlocked("u"));

        clock.advanceSeconds(59);
        assertTrue(limiter.isBlocked("u"), "锁定期未满仍应锁定");
        clock.advanceSeconds(1);
        assertFalse(limiter.isBlocked("u"), "锁定期满应解除");
        assertEquals(0, limiter.failureCount("u"));

        limiter.recordFailure("u");
        assertEquals(1, limiter.failureCount("u"), "解锁后应重新计数");
    }

    @Test
    @DisplayName("失败窗口过期后重新计数，不会累积陈年失败")
    void failureWindowExpires() {
        MutableClock clock = new MutableClock(T0);
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(5, 900, clock);
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        assertEquals(2, limiter.failureCount("u"));

        clock.advanceSeconds(901);
        assertFalse(limiter.isBlocked("u"));
        limiter.recordFailure("u");
        assertEquals(1, limiter.failureCount("u"), "窗口过期后应从 1 重新计数");
    }

    @Test
    @DisplayName("登录成功清零计数")
    void resetClearsFailures() {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(5, 900, new MutableClock(T0));
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        limiter.recordFailure("u");
        limiter.reset("u");
        assertEquals(0, limiter.failureCount("u"));
        assertFalse(limiter.isBlocked("u"));

        limiter.recordFailure("u");
        assertEquals(1, limiter.failureCount("u"), "重置后重新计数");
    }

    @Test
    @DisplayName("不同用户互不影响；空 key 直接忽略")
    void keysAreIsolated() {
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(3, 60, new MutableClock(T0));
        limiter.recordFailure("a");
        limiter.recordFailure("a");
        limiter.recordFailure("a");
        assertTrue(limiter.isBlocked("a"));
        assertFalse(limiter.isBlocked("b"));
        assertEquals(0, limiter.failureCount("b"));

        limiter.recordFailure(null);
        limiter.recordFailure("");
        assertFalse(limiter.isBlocked(null));
        assertFalse(limiter.isBlocked(" "));
        assertEquals(0, limiter.failureCount(null));
    }

    @Test
    @DisplayName("非法阈值或窗口直接拒绝")
    void rejectsInvalidConfig() {
        Clock clock = new MutableClock(T0);
        assertThrows(IllegalArgumentException.class, () -> new LoginAttemptLimiter(0, 900, clock));
        assertThrows(IllegalArgumentException.class, () -> new LoginAttemptLimiter(5, 0, clock));
    }

    /** 可手动拨动的测试时钟。 */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advanceSeconds(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
