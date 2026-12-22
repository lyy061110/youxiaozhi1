package com.youxiaozhi.parser;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TextChunker 纯逻辑单元测试（不依赖 Spring 上下文与数据库）：
 * 重点验证硬切/标题截断不会把 UTF-16 代理对（emoji 等）切成孤立代理。
 */
class TextChunkerTest {

    private static final String EMOJI = "😀"; // UTF-16 长度 2：一个高位代理 + 一个低位代理

    @Test
    @DisplayName("超长单段硬切不拆代理对，切出的块仍 ≤ 1000 字符且拼接后与原文一致")
    void hardCutShouldNotSplitSurrogatePairs() {
        String text = EMOJI.repeat(600); // 1200 chars > 1000
        List<ChunkDraft> chunks = TextChunker.chunk("t", "k", null, text);

        assertFalse(chunks.isEmpty(), "应切出至少一个块");
        StringBuilder joined = new StringBuilder();
        for (ChunkDraft chunk : chunks) {
            String content = chunk.content();
            assertTrue(content.length() <= TextChunker.MAX_CHUNK_CHARS,
                    "块长度超限: " + content.length());
            assertFalse(Character.isLowSurrogate(content.charAt(0)), "块开头出现孤立低位代理");
            assertFalse(Character.isHighSurrogate(content.charAt(content.length() - 1)), "块结尾出现孤立高位代理");
            joined.append(content);
        }
        assertEquals(text, joined.toString(), "所有块拼接后应与原文完全一致");
    }

    @Test
    @DisplayName("超长标题路径截断不拆代理对（512 字符上限前退一位）")
    void headingCutShouldNotSplitSurrogatePairs() {
        String heading = "a" + EMOJI.repeat(300); // 601 chars，截断点 512 落在代理对中间
        List<ChunkDraft> chunks = TextChunker.chunk("t", "k", null, "# " + heading + "\n\n正文");

        assertEquals(1, chunks.size());
        String h = chunks.get(0).heading();
        assertNotNull(h);
        assertTrue(h.length() <= 512, "heading 长度应 <= 512，实际 " + h.length());
        assertFalse(Character.isHighSurrogate(h.charAt(h.length() - 1)), "heading 不应以孤立高位代理结尾");
        assertFalse(Character.isLowSurrogate(h.charAt(0)), "heading 不应以孤立低位代理开头");
    }

    @Test
    @DisplayName("普通 Markdown 文本切分行为不回归：标题路径 + 正文、sourceKey 连续")
    void normalTextShouldKeepExistingBehavior() {
        List<ChunkDraft> chunks = TextChunker.chunk(
                "文档标题", "upload:abc", "https://example.test/doc",
                "# 第一章\n\n第一段。\n\n第二段。\n\n## 小节\n\n小节内容。");

        assertEquals(2, chunks.size());
        assertEquals("第一章", chunks.get(0).heading());
        assertTrue(chunks.get(0).content().startsWith("第一章\n"));
        assertEquals("upload:abc#0", chunks.get(0).sourceKey());
        assertEquals("第一章 > 小节", chunks.get(1).heading());
        assertEquals("upload:abc#1", chunks.get(1).sourceKey());
        assertEquals("chunk-1", chunks.get(1).anchor());
    }
}
