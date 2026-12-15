package com.youxiaozhi.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * REST 端点覆盖测试：补齐契约 25 条端点中 AuthAccessControlTest / ChatAnswerTest /
 * KnowledgePublishTest / TicketWorkflowTest 未直接覆盖的分支。
 *
 * <p>全部用例运行在 @Transactional 事务内，结束后自动回滚；不调用真实 DeepSeek，
 * 需要问答时通过故障注入 LLM_ERROR 走抽取式兜底。</p>
 */
class ApiEndpointCoverageTest extends ApiTestBase {

    private static final String TAG = "API-COV-" + UUID.randomUUID().toString().substring(0, 8);

    // ---------------------------------------------------------------- 认证

    @Test
    @DisplayName("F01 不存在用户与空参数登录失败 → 40100 / 40000")
    void loginFailures() throws Exception {
        MvcResult unknown = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"no_such_user\",\"password\":\"x\"}"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertErrorShape(parse(unknown), 40100);

        MvcResult blank = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(blank), 40000);
    }

    // ---------------------------------------------------------------- 知识库

    @Test
    @DisplayName("F03 文档列表分页/筛选/排序 + 详情 + 404")
    void knowledgeListDetailAndNotFound() throws Exception {
        String token = token("user01");

        mvc.perform(get("/api/knowledge/documents")
                        .param("page", "1").param("size", "5")
                        .param("status", "PUBLISHED").param("sort", "createdAtDesc")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").isNumber())
                .andExpect(jsonPath("$.data.list").isArray())
                .andExpect(jsonPath("$.data.list.length()").value(5));

        MvcResult keyword = mvc.perform(get("/api/knowledge/documents")
                        .param("keyword", "转专业")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode list = parse(keyword).path("data").path("list");
        assertTrue(list.isArray());

        MvcResult badStatus = mvc.perform(get("/api/knowledge/documents")
                        .param("status", "UNKNOWN")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badStatus), 40000);

        MvcResult badSort = mvc.perform(get("/api/knowledge/documents")
                        .param("sort", "titleAsc")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badSort), 40000);

        Long docId = jdbc.queryForObject(
                "SELECT id FROM knowledge_document ORDER BY id LIMIT 1", Long.class);
        MvcResult detail = mvc.perform(get("/api/knowledge/documents/" + docId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(docId))
                .andReturn();
        JsonNode data = parse(detail).path("data");
        assertTrue(data.has("chunkCount"));
        assertTrue(data.has("businessCategory"));
        assertTrue(data.has("parseError"));

        MvcResult missing = mvc.perform(get("/api/knowledge/documents/999999999")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andReturn();
        assertErrorShape(parse(missing), 40400);
    }

    @Test
    @DisplayName("F04 上传 DOCX 被拒 → 41300；上传 TXT → OFFLINE；重解析保持状态")
    void uploadValidationAndReparse() throws Exception {
        String editor = token("editor01");

        MockMultipartFile docx = new MockMultipartFile(
                "file", "bad.docx", "application/octet-stream", "fake".getBytes(StandardCharsets.UTF_8));
        MvcResult rejected = mvc.perform(multipart("/api/knowledge/documents")
                        .file(docx)
                        .header("Authorization", "Bearer " + editor))
                .andExpect(status().isPayloadTooLarge())
                .andReturn();
        assertErrorShape(parse(rejected), 41300);

        String body = "# 临时测试文档\n\n" + TAG + " 这是一段用于上传接口验证的正文。\n\n## 办理说明\n\n携带学生证到办事大厅办理。\n";
        MockMultipartFile txt = new MockMultipartFile(
                "file", "coverage-upload.txt", "text/plain", body.getBytes(StandardCharsets.UTF_8));
        MvcResult uploaded = mvc.perform(multipart("/api/knowledge/documents")
                        .file(txt)
                        .param("title", TAG + "-上传测试")
                        .header("Authorization", "Bearer " + editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("OFFLINE"))
                .andReturn();
        JsonNode data = parse(uploaded).path("data");
        long docId = data.path("id").asLong();
        int chunks = data.path("chunkCount").asInt();
        assertTrue(docId > 0);
        assertTrue(chunks > 0, "上传应生成至少一个 chunk：" + data);
        assertTrue(data.path("parseError").isNull());

        // 重解析：OFFLINE 状态保持不变
        MvcResult reparsed = mvc.perform(post("/api/knowledge/documents/" + docId + "/reparse")
                        .header("Authorization", "Bearer " + editor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("OFFLINE"))
                .andReturn();
        assertTrue(parse(reparsed).path("data").path("chunkCount").asInt() > 0);

        // 非编辑员上传 → 40300
        MockMultipartFile txt2 = new MockMultipartFile(
                "file", "x.txt", "text/plain", "测试".getBytes(StandardCharsets.UTF_8));
        String user = token("user01");
        MvcResult forbidden = mvc.perform(multipart("/api/knowledge/documents")
                        .file(txt2)
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isForbidden())
                .andReturn();
        assertErrorShape(parse(forbidden), 40300);
    }

    // ---------------------------------------------------------------- 会话 / 问答 / 反馈

    @Test
    @DisplayName("F06/F09/F11 会话列表 → 提问 → 转人工 → 接管 → 坐席代回 → 反馈")
    void fullChatLifecycle() throws Exception {
        String admin = token("admin01");
        String user = token("user01");
        String agent = token("agent01");

        MvcResult created = mvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + TAG + "-会话\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andReturn();
        long sessionId = parse(created).path("data").path("id").asLong();

        // 会话列表（USER 本人可见）与 status 筛选
        MvcResult sessions = mvc.perform(get("/api/chat/sessions")
                        .param("status", "ACTIVE").param("size", "100")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode list = parse(sessions).path("data").path("list");
        Long user01Id = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'user01'", Long.class);
        boolean found = false;
        for (JsonNode row : list) {
            if (row.path("id").asLong() == sessionId) {
                found = true;
                assertTrue(row.has("ownerName"));
                assertTrue(row.has("messageCount"));
            }
            assertEquals(user01Id.longValue(), row.path("ownerId").asLong(),
                    "USER 只能看到本人会话");
        }
        assertTrue(found, "新建会话应在列表中");

        // 非法 status 筛选 → 40000
        MvcResult badStatus = mvc.perform(get("/api/chat/sessions")
                        .param("status", "WHATEVER")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badStatus), 40000);

        // LLM_ERROR 故障下提问 → 抽取式兜底，含 citations
        setFault(admin, "LLM_ERROR", true);
        try {
            String question = "转专业怎么申请？";
            MvcResult asked = mvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                            .header("Authorization", "Bearer " + user)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("content", question))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andReturn();
            JsonNode askData = parse(asked).path("data");
            long assistantId = askData.path("assistantMessage").path("id").asLong();
            assertTrue(assistantId > 0);
            assertTrue(askData.path("assistantMessage").path("citations").isArray());
            assertTrue(askData.path("assistantMessage").path("degraded").asBoolean());
        } finally {
            setFault(admin, "LLM_ERROR", false);
        }

        // 消息列表
        MvcResult messages = mvc.perform(get("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode msgList = parse(messages).path("data").path("list");
        assertTrue(msgList.size() >= 2);
        long assistantId = msgList.get(msgList.size() - 1).path("id").asLong();
        assertEquals("ASSISTANT", msgList.get(msgList.size() - 1).path("role").asText());

        // 反馈：非法 rating → 40000；UP 成功；USER 反馈 SYSTEM/USER 消息 → 40400
        MvcResult badRating = mvc.perform(post("/api/chat/messages/" + assistantId + "/feedback")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":\"LOVE\"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badRating), 40000);

        mvc.perform(post("/api/chat/messages/" + assistantId + "/feedback")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":\"UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rating").value("UP"));

        long userMessageId = msgList.get(0).path("id").asLong();
        MvcResult feedbackNonAssistant = mvc.perform(post("/api/chat/messages/" + userMessageId + "/feedback")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rating\":\"UP\"}"))
                .andExpect(status().isNotFound())
                .andReturn();
        assertErrorShape(parse(feedbackNonAssistant), 40400);

        // 转人工：ACTIVE → WAITING_HUMAN；再次转人工 → 40900
        mvc.perform(post("/api/chat/sessions/" + sessionId + "/handoff")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WAITING_HUMAN"));
        MvcResult handoffAgain = mvc.perform(post("/api/chat/sessions/" + sessionId + "/handoff")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isConflict())
                .andReturn();
        assertErrorShape(parse(handoffAgain), 40900);

        // 未接管时 AGENT 代回 → 40900
        MvcResult earlyReply = mvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                        .header("Authorization", "Bearer " + agent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"坐席还未接管\"}"))
                .andExpect(status().isConflict())
                .andReturn();
        assertErrorShape(parse(earlyReply), 40900);

        // 接管：WAITING_HUMAN → HUMAN_ACTIVE；重复接管 → 40900
        mvc.perform(post("/api/chat/sessions/" + sessionId + "/takeover")
                        .header("Authorization", "Bearer " + agent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("HUMAN_ACTIVE"))
                .andExpect(jsonPath("$.data.agentName").isNotEmpty());
        MvcResult takeoverAgain = mvc.perform(post("/api/chat/sessions/" + sessionId + "/takeover")
                        .header("Authorization", "Bearer " + agent))
                .andExpect(status().isConflict())
                .andReturn();
        assertErrorShape(parse(takeoverAgain), 40900);

        // 人工接管后 AGENT 代回（同样走降级兜底，不真调模型）
        setFault(admin, "RETRIEVAL_EMPTY", true);
        try {
            mvc.perform(post("/api/chat/sessions/" + sessionId + "/messages")
                            .header("Authorization", "Bearer " + agent)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"content\":\"坐席代回测试\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.userMessage.content").value("坐席代回测试"));
        } finally {
            setFault(admin, "RETRIEVAL_EMPTY", false);
        }

        // 越权：AGENT 不能建会话；USER 不能接管；USER 不能看他人会话消息
        MvcResult agentCreate = mvc.perform(post("/api/chat/sessions")
                        .header("Authorization", "Bearer " + agent))
                .andExpect(status().isForbidden())
                .andReturn();
        assertErrorShape(parse(agentCreate), 40300);

        MvcResult userTakeover = mvc.perform(post("/api/chat/sessions/" + sessionId + "/takeover")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isForbidden())
                .andReturn();
        assertErrorShape(parse(userTakeover), 40300);

        // seed 会话 9001 属于 user01，用一个非本人会话验证 40300：
        // 直接插入一个归属其他用户的会话行，USER 访问应被拒
        jdbc.update("INSERT INTO chat_session (title, owner_id, status) VALUES (?,?,?)",
                TAG + "-他人会话", 999999L, "ACTIVE");
        Long otherSessionId = jdbc.queryForObject(
                "SELECT id FROM chat_session WHERE title = ?", Long.class, TAG + "-他人会话");
        MvcResult otherMessages = mvc.perform(get("/api/chat/sessions/" + otherSessionId + "/messages")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isForbidden())
                .andReturn();
        assertErrorShape(parse(otherMessages), 40300);
    }

    // ---------------------------------------------------------------- 工单

    @Test
    @DisplayName("F10 工单创建校验、列表筛选、REJECTED 流转与历史查询、越权")
    void ticketValidationListAndHistory() throws Exception {
        String user = token("user01");
        String agent = token("agent01");
        String admin = token("admin01");
        String supervisor = token("supervisor01");

        MvcResult badCategory = mvc.perform(post("/api/tickets")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"category\":\"不存在的目录\"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badCategory), 40000);

        MvcResult badPriority = mvc.perform(post("/api/tickets")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"x\",\"priority\":\"SUPER\"}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badPriority), 40000);

        MvcResult created = mvc.perform(post("/api/tickets")
                        .header("Authorization", "Bearer " + user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"" + TAG + "-工单\",\"content\":\"覆盖测试\","
                                + "\"category\":\"综合通知\",\"priority\":\"URGENT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OPEN"))
                .andReturn();
        long ticketId = parse(created).path("data").path("id").asLong();

        // 列表筛选
        MvcResult filtered = mvc.perform(get("/api/tickets")
                        .param("priority", "URGENT").param("category", "综合通知")
                        .param("status", "OPEN").param("size", "100")
                        .header("Authorization", "Bearer " + user))
                .andExpect(status().isOk())
                .andReturn();
        boolean found = false;
        for (JsonNode row : parse(filtered).path("data").path("list")) {
            if (row.path("id").asLong() == ticketId) {
                found = true;
            }
        }
        assertTrue(found, "筛选结果应包含新工单");

        // 越权：KB_EDITOR 不能看工单列表；USER 不能看他人（不存在的 id 是 404）
        MvcResult editorList = mvc.perform(get("/api/tickets")
                        .header("Authorization", "Bearer " + token("editor01")))
                .andExpect(status().isForbidden())
                .andReturn();
        assertErrorShape(parse(editorList), 40300);

        // OPEN → REJECTED 合法
        MvcResult rejected = mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .header("Authorization", "Bearer " + supervisor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetStatus\":\"REJECTED\",\"remark\":\"覆盖测试驳回\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"))
                .andExpect(jsonPath("$.data.ticket.status").value("REJECTED"))
                .andReturn();
        JsonNode data = parse(rejected).path("data");
        assertTrue(data.path("history").isArray() && data.path("history").size() >= 2);

        // 终态再流转 → 40900
        MvcResult illegal = mvc.perform(patch("/api/tickets/" + ticketId + "/status")
                        .header("Authorization", "Bearer " + agent)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetStatus\":\"ASSIGNED\"}"))
                .andExpect(status().isConflict())
                .andReturn();
        assertErrorShape(parse(illegal), 40900);

        // 完整留痕 GET：ADMIN/AGENT/SUPERVISOR/USER(本人) 均可查
        for (String token : List.of(admin, agent, supervisor, user)) {
            MvcResult history = mvc.perform(get("/api/tickets/" + ticketId + "/history")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andReturn();
            JsonNode entries = parse(history).path("data");
            assertTrue(entries.isArray() && entries.size() == 2, "应有一条创建 + 一条驳回留痕：" + entries);
            assertTrue(entries.get(0).has("createdAt"));
            assertTrue(entries.get(0).has("operator"));
        }

        // 不存在工单 → 40400
        MvcResult missingHistory = mvc.perform(get("/api/tickets/999999999/history")
                        .header("Authorization", "Bearer " + agent))
                .andExpect(status().isNotFound())
                .andReturn();
        assertErrorShape(parse(missingHistory), 40400);
    }

    // ---------------------------------------------------------------- 报表 / 管理

    @Test
    @DisplayName("F12 两个报表返回口径与真实聚合，days 非法 → 40000；非角色 40300")
    void reportsShouldReturnDefinitionAndValidateDays() throws Exception {
        String admin = token("admin01");
        String supervisor = token("supervisor01");

        for (String token : List.of(admin, supervisor)) {
            MvcResult knowledge = mvc.perform(get("/api/reports/knowledge-usage")
                            .param("days", "7")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.periodDays").value(7))
                    .andReturn();
            JsonNode kd = parse(knowledge).path("data");
            assertTrue(kd.has("qaTotal"));
            assertTrue(kd.has("citationHitRate"));
            assertTrue(kd.has("noAnswerRate"));
            assertTrue(kd.has("satisfaction"));
            assertTrue(kd.has("avgResponseMs"));
            assertTrue(kd.path("definition").has("qaTotal"));

            MvcResult model = mvc.perform(get("/api/reports/model-usage")
                            .param("days", "30")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.periodDays").value(30))
                    .andReturn();
            JsonNode md = parse(model).path("data");
            assertTrue(md.has("calls"));
            assertTrue(md.has("p50Ms"));
            assertTrue(md.has("p95Ms"));
            assertTrue(md.has("promptTokens"));
            assertTrue(md.has("completionTokens"));
            assertTrue(md.has("estimatedCost"));
            assertTrue(md.has("failures"));
            assertTrue(md.path("definition").has("estimatedCost"));
        }

        MvcResult badDays = mvc.perform(get("/api/reports/knowledge-usage")
                        .param("days", "0")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badDays), 40000);

        // AGENT / USER / KB_EDITOR 无权看报表
        for (String username : List.of("agent01", "user01", "editor01")) {
            MvcResult forbidden = mvc.perform(get("/api/reports/model-usage")
                            .header("Authorization", "Bearer " + token(username)))
                    .andExpect(status().isForbidden())
                    .andReturn();
            assertErrorShape(parse(forbidden), 40300);
        }
    }

    @Test
    @DisplayName("Admin 用户列表/审计筛选/故障注入参数校验")
    void adminEndpoints() throws Exception {
        String admin = token("admin01");

        MvcResult users = mvc.perform(get("/api/admin/users")
                        .param("role", "USER")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode list = parse(users).path("data").path("list");
        assertTrue(list.isArray() && list.size() > 0);
        for (JsonNode user : list) {
            assertEquals("USER", user.path("role").asText());
            assertFalse(user.has("password"), "用户列表不得返回密码哈希");
            assertTrue(user.has("enabled"));
            assertTrue(user.has("createdAt"));
        }

        MvcResult badRole = mvc.perform(get("/api/admin/users")
                        .param("role", "ROOT")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badRole), 40000);

        // 审计日志 action 筛选
        MvcResult audit = mvc.perform(get("/api/admin/audit-logs")
                        .param("action", "LOGIN").param("page", "1").param("size", "10")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode auditList = parse(audit).path("data").path("list");
        assertTrue(auditList.isArray());
        for (JsonNode row : auditList) {
            assertEquals("LOGIN", row.path("action").asText());
            assertNotNull(row.path("operator").asText());
        }

        MvcResult badFault = mvc.perform(post("/api/admin/fault-injection")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fault\":\"NOT_A_FAULT\",\"enabled\":true}"))
                .andExpect(status().isBadRequest())
                .andReturn();
        assertErrorShape(parse(badFault), 40000);

        // 非 ADMIN 访问管理端点 → 40300
        for (String username : List.of("editor01", "agent01", "user01", "supervisor01")) {
            MvcResult forbidden = mvc.perform(get("/api/admin/users")
                            .header("Authorization", "Bearer " + token(username)))
                    .andExpect(status().isForbidden())
                    .andReturn();
            assertErrorShape(parse(forbidden), 40300);
        }
    }

    // ---------------------------------------------------------------- 工具

    private void setFault(String adminToken, String fault, boolean enabled) throws Exception {
        MvcResult result = mvc.perform(post("/api/admin/fault-injection")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fault\":\"" + fault + "\",\"enabled\":" + enabled + "}"))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(0, parse(result).path("code").asInt(-1), safeBody(result));
    }
}
