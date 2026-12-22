package com.youxiaozhi.rag;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MarkdownChunker 纯逻辑单元测试（不依赖 Spring 上下文与数据库）：
 * 重点验证硬切与标题路径截断不会把 UTF-16 代理对（emoji 等）切成孤立代理。
 */
class MarkdownChunkerTest {

    private static final String EMOJI = "😀"; // UTF-16 长度 2

    @Test
    @DisplayName("超长无句读段落硬切不拆代理对，块长度 ≤ 1000 且拼接还原一致")
    void hardCutShouldNotSplitSurrogatePairs() {
        String body = EMOJI.repeat(600); // 1200 chars > 1000
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.chunk(body);

        assertFalse(chunks.isEmpty(), "应切出至少一个块");
        StringBuilder joined = new StringBuilder();
        for (MarkdownChunker.Chunk chunk : chunks) {
            String content = chunk.content();
            assertTrue(content.length() <= MarkdownChunker.MAX_CHUNK_CHARS,
                    "块长度超限: " + content.length());
            assertFalse(Character.isLowSurrogate(content.charAt(0)), "块开头出现孤立低位代理");
            assertFalse(Character.isHighSurrogate(content.charAt(content.length() - 1)), "块结尾出现孤立高位代理");
            joined.append(content);
        }
        assertEquals(body, joined.toString(), "所有块拼接后应与正文完全一致");
    }

    @Test
    @DisplayName("带标题前缀时 limit 为奇数，硬切点落在代理对中间也要前退一位")
    void hardCutWithOddLimitShouldNotSplitSurrogatePairs() {
        // 标题 "标题"(2) + "\n"(1) → 前缀 3 字符，limit = 1000 - 3 = 997（奇数）
        String body = "# 标题\n\n" + EMOJI.repeat(600);
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.chunk(body);

        StringBuilder pieces = new StringBuilder();
        for (MarkdownChunker.Chunk chunk : chunks) {
            String content = chunk.content();
            assertTrue(content.length() <= MarkdownChunker.MAX_CHUNK_CHARS + 100,
                    "块长度异常: " + content.length());
            assertFalse(Character.isLowSurrogate(content.charAt(0)), "块开头出现孤立低位代理");
            assertFalse(Character.isHighSurrogate(content.charAt(content.length() - 1)), "块结尾出现孤立高位代理");
            assertTrue(content.startsWith("标题\n"), "块应带标题路径前缀");
            pieces.append(content.substring("标题\n".length()));
        }
        assertEquals(EMOJI.repeat(600), pieces.toString(), "去掉前缀后应与正文完全一致");
    }

    @Test
    @DisplayName("超长标题路径截断（300 字符上限）不拆代理对")
    void headingPathCutShouldNotSplitSurrogatePairs() {
        String heading = "a" + EMOJI.repeat(200); // 401 chars，截断点 300 落在代理对中间
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.chunk("# " + heading + "\n\n正文");

        assertEquals(1, chunks.size());
        String path = chunks.get(0).heading();
        assertTrue(path.length() <= 300, "标题路径长度应 <= 300，实际 " + path.length());
        assertFalse(Character.isHighSurrogate(path.charAt(path.length() - 1)), "路径不应以孤立高位代理结尾");
        assertFalse(Character.isLowSurrogate(path.charAt(0)), "路径不应以孤立低位代理开头");
    }

    @Test
    @DisplayName("普通 Markdown 行为不回归：front matter 解析与标题层级路径")
    void normalMarkdownShouldKeepExistingBehavior() {
        MarkdownChunker.Parsed parsed = MarkdownChunker.parse(
                "---\ntitle: 转专业指南\nurl: https://example.test/a\n---\n# 总则\n\n内容一。\n\n## 细则\n\n内容二。");
        assertEquals("转专业指南", parsed.title());
        assertEquals("https://example.test/a", parsed.url());

        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.chunk(parsed.body());
        assertEquals(2, chunks.size());
        assertEquals("总则", chunks.get(0).heading());
        assertTrue(chunks.get(0).content().startsWith("总则\n"));
        assertEquals("总则 > 细则", chunks.get(1).heading());
        assertEquals("总则 > 细则\n内容二。", chunks.get(1).content());
    }
}
