package com.youxiaozhi.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** DocumentService 的纯逻辑单元测试（不依赖 Spring 上下文与数据库）。 */
class DocumentServiceTest {

    @Test
    @DisplayName("escapeLike：% 与 _ 被转义为字面量，! 自身先转义")
    void escapeLikeShouldEscapeWildcards() {
        assertEquals("50!%", DocumentService.escapeLike("50%"));
        assertEquals("a!_b", DocumentService.escapeLike("a_b"));
        assertEquals("x!!y", DocumentService.escapeLike("x!y"));
        assertEquals("!!!%!_!!", DocumentService.escapeLike("!%_!"));
    }

    @Test
    @DisplayName("escapeLike：普通中文/英文关键字原样返回")
    void escapeLikeShouldKeepPlainKeywordUnchanged() {
        assertEquals("转专业怎么申请？", DocumentService.escapeLike("转专业怎么申请？"));
        assertEquals("policy 2026", DocumentService.escapeLike("policy 2026"));
        assertEquals("", DocumentService.escapeLike(""));
    }
}
