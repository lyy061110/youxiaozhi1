package com.youxiaozhi.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** ChatSessionService 的纯逻辑单元测试（不依赖 Spring 上下文与数据库）。 */
class ChatSessionServiceTest {

    @Test
    @DisplayName("分页 size<=0 取默认 20，与其它分页接口一致")
    void nonPositiveSizeShouldDefaultTo20() {
        assertEquals(20, ChatSessionService.normalizePageSize(0));
        assertEquals(20, ChatSessionService.normalizePageSize(-5));
    }

    @Test
    @DisplayName("分页 size 正常值与上限 100")
    void sizeShouldBeClampedTo1to100() {
        assertEquals(1, ChatSessionService.normalizePageSize(1));
        assertEquals(20, ChatSessionService.normalizePageSize(20));
        assertEquals(50, ChatSessionService.normalizePageSize(50));
        assertEquals(100, ChatSessionService.normalizePageSize(100));
        assertEquals(100, ChatSessionService.normalizePageSize(500));
    }
}
