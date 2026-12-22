package com.youxiaozhi.service;

import com.youxiaozhi.common.AuditLogService;
import com.youxiaozhi.common.AuthContext;
import com.youxiaozhi.common.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TicketService 创建工单的会话归属校验（Mockito 纯单元测试，不依赖 Spring 上下文与数据库）。
 */
class TicketServiceTest {

    private JdbcTemplate jdbc;
    private ChatSessionService sessions;
    private TicketService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        sessions = mock(ChatSessionService.class);
        service = new TicketService(jdbc, mock(AuditLogService.class), sessions);
        AuthContext.set(new AuthContext.User(1L, "user01", "用户", "USER"));
    }

    @AfterEach
    void tearDown() {
        AuthContext.clear();
    }

    @Test
    @DisplayName("创建工单传入他人的 sessionId → 40300，且不写库")
    void createWithForeignSessionShouldBeForbidden() {
        when(sessions.requireOwned(42L, 1L))
                .thenThrow(new BizException(40300, "越权：该会话不属于当前用户"));

        BizException ex = assertThrows(BizException.class,
                () -> service.create(42L, "标题", null, null, null));

        assertEquals(40300, ex.getCode());
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("创建工单传入不存在的 sessionId → 40400，且不写库")
    void createWithMissingSessionShouldBeNotFound() {
        when(sessions.requireOwned(43L, 1L))
                .thenThrow(new NoSuchElementException("会话不存在: 43"));

        assertThrows(NoSuchElementException.class,
                () -> service.create(43L, "标题", null, null, null));

        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("基础参数校验先于会话校验：title 为空 → 40000，不触发会话查询")
    void paramValidationHappensBeforeSessionCheck() {
        BizException ex = assertThrows(BizException.class,
                () -> service.create(42L, "   ", null, null, null));

        assertEquals(40000, ex.getCode());
        verifyNoInteractions(sessions);
        verifyNoInteractions(jdbc);
    }

    @Test
    @DisplayName("sessionId 为空时不校验会话归属")
    void createWithoutSessionShouldNotCheckOwnership() {
        BizException ex = assertThrows(BizException.class,
                () -> service.create(null, "标题", "不存在的目录", null, null));

        assertEquals(40000, ex.getCode());
        verifyNoInteractions(sessions);
    }
}
