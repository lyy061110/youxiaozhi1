#!/usr/bin/env bash
# 优小智后端 REST 接口 curl 全链路演示脚本
# 用法：
#   ./scripts/demo-curl.sh              # 默认：故障注入走抽取式降级，不消耗真实 LLM，约 5~10 秒
#   REAL_LLM=1 ./scripts/demo-curl.sh   # 额外执行一次真实 DeepSeek 问答
# 前置：后端已启动（默认 http://127.0.0.1:8090），数据库 knowncache 已存在。
set -uo pipefail

BASE="${BASE:-http://127.0.0.1:8090}"
PASS="${PASS:-demo1234}"
REAL_LLM="${REAL_LLM:-0}"
TMP_DIR="$(mktemp -d /tmp/youxiaozhi-demo.XXXXXX)"
trap 'rm -rf "$TMP_DIR"' EXIT

say()  { printf '\n\033[1;36m== %s ==\033[0m\n' "$*"; }
ok()   { printf '\033[1;32m[OK]\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31m[FAIL]\033[0m %s\n' "$*" >&2; exit 1; }

# request <METHOD> <PATH> <TOKEN|-> [JSON_BODY]
request() {
  local method="$1" path="$2" token="$3" body="${4:-}"
  local args=(-sS -X "$method" "$BASE$path" -H 'Accept: application/json')
  if [[ "$token" != "-" ]]; then
    args+=(-H "Authorization: Bearer $token")
  fi
  if [[ -n "$body" ]]; then
    args+=(-H 'Content-Type: application/json' -d "$body")
  fi
  curl "${args[@]}"
}

# multipart upload <PATH> <TOKEN> <FILE> <TITLE>
upload() {
  curl -sS -X POST "$BASE$1" \
    -H "Authorization: Bearer $2" \
    -H 'Accept: application/json' \
    -F "file=@$3" -F "title=$4"
}

expect_code() {
  local resp="$1" expected="$2" label="$3"
  local got
  got="$(jq -r '.code // "no-code"' <<<"$resp")"
  if [[ "$got" != "$expected" ]]; then
    printf '%s\n' "$resp" >&2
    fail "$label 期望 code=$expected，实际 code=$got"
  fi
}

login() {
  local username="$1" resp
  resp="$(request POST /api/auth/login - "{\"username\":\"$username\",\"password\":\"$PASS\"}")"
  expect_code "$resp" 0 "登录 $username"
  jq -r '.data.token' <<<"$resp"
}

say "0. 健康检查：未登录访问 /api/auth/me 应返回 HTTP 401 + code 40100"
status_code="$(curl -sS -o "$TMP_DIR/unauth.json" -w '%{http_code}' "$BASE/api/auth/me")"
expect_code "$(cat "$TMP_DIR/unauth.json")" 40100 "未登录访问"
[[ "$status_code" == "401" ]] || fail "未登录 HTTP 状态应为 401，实际 $status_code"
ok "未登录被拒（HTTP $status_code / code 40100），响应带 traceId"

say "1. 登录 5 个角色并查询 /api/auth/me"
ADMIN="$(login admin01)"
EDITOR="$(login editor01)"
AGENT="$(login agent01)"
USER="$(login user01)"
SUPERVISOR="$(login supervisor01)"
for pair in "admin01:$ADMIN" "editor01:$EDITOR" "agent01:$AGENT" "user01:$USER" "supervisor01:$SUPERVISOR"; do
  name="${pair%%:*}"; tok="${pair#*:}"
  resp="$(request GET /api/auth/me "$tok")"
  expect_code "$resp" 0 "GET /api/auth/me ($name)"
  ok "$name -> $(jq -c '{id:.data.id,username:.data.username,role:.data.role}' <<<"$resp")"
done

say "2. 越权校验：USER 发布文档 / 查审计 / 改工单状态 均应 403 + code 40300"
for spec in \
  "POST:/api/knowledge/documents/1/publish:" \
  "GET:/api/admin/audit-logs:" \
  "PATCH:/api/tickets/1/status:{\"targetStatus\":\"ASSIGNED\"}"; do
  IFS=':' read -r m p b <<<"$spec"
  resp="$(request "$m" "$p" "$USER" "$b")"
  expect_code "$resp" 40300 "越权 $m $p"
  ok "$m $p -> 40300 $(jq -r '.message' <<<"$resp")"
done

say "3. 知识库：分页列表 + 详情 + 上传 TXT + 重解析 + 发布/下线状态机"
resp="$(request GET '/api/knowledge/documents?page=1&size=3&status=PUBLISHED&sort=updatedAtDesc' "$USER")"
expect_code "$resp" 0 "文档列表"
ok "文档总数 total=$(jq -r '.data.total' <<<"$resp")，当前页返回 $(jq -r '.data.list|length' <<<"$resp") 条"
DOC_ID="$(jq -r '.data.list[0].id' <<<"$resp")"
resp="$(request GET "/api/knowledge/documents/$DOC_ID" "$USER")"
expect_code "$resp" 0 "文档详情"
ok "详情：$(jq -c '.data|{id,title,status,chunkCount,businessCategory,publishedAt}' <<<"$resp")"

cat > "$TMP_DIR/demo.txt" <<'EOF'
# 教室临时借用流程（curl 演示文档）

## 申请条件
本校在读学生因社团活动或课程实践需要，可申请临时借用教学场所。

## 办理流程
提前三个工作日通过办事大厅提交申请，经学院审核后由教务处统一安排教室。
EOF
resp="$(upload /api/knowledge/documents "$EDITOR" "$TMP_DIR/demo.txt" "curl演示-教室临时借用流程")"
expect_code "$resp" 0 "上传文档"
NEW_DOC_ID="$(jq -r '.data.id' <<<"$resp")"
ok "上传成功：$(jq -c '.data|{id,status,chunkCount,parseError}' <<<"$resp")"

resp="$(request POST "/api/knowledge/documents/$NEW_DOC_ID/reparse" "$EDITOR")"
expect_code "$resp" 0 "重解析"
ok "重解析：$(jq -c '.data' <<<"$resp")"

resp="$(request POST "/api/knowledge/documents/$NEW_DOC_ID/publish" "$EDITOR")"
expect_code "$resp" 0 "发布文档"
ok "发布：$(jq -c '.data' <<<"$resp")"

resp="$(request POST "/api/knowledge/documents/$NEW_DOC_ID/publish" "$EDITOR")"
expect_code "$resp" 40900 "重复发布"
ok "重复发布被拒：$(jq -r '.message' <<<"$resp")"

resp="$(request POST "/api/knowledge/documents/$NEW_DOC_ID/offline" "$EDITOR")"
expect_code "$resp" 0 "下线文档"
ok "下线：$(jq -c '.data' <<<"$resp")"

say "4. 故障注入 + 会话问答（LLM_ERROR 走抽取式兜底，不消耗真实模型）"
resp="$(request POST /api/admin/fault-injection "$ADMIN" '{"fault":"LLM_ERROR","enabled":true}')"
expect_code "$resp" 0 "开启故障注入"
ok "开启：$(jq -c '.data' <<<"$resp")"

resp="$(request POST /api/chat/sessions "$USER" '{"title":"curl演示会话"}')"
expect_code "$resp" 0 "创建会话"
SESSION_ID="$(jq -r '.data.id' <<<"$resp")"
ok "创建会话：$(jq -c '.data' <<<"$resp")"

resp="$(request POST "/api/chat/sessions/$SESSION_ID/messages" "$USER" '{"content":"转专业怎么申请？"}')"
expect_code "$resp" 0 "提问"
ASSISTANT_ID="$(jq -r '.data.assistantMessage.id' <<<"$resp")"
ok "用户消息：$(jq -c '.data.userMessage' <<<"$resp")"
ok "助手消息：$(jq -c '.data.assistantMessage|{id,confidence,needHuman,degraded,citationCount:(.citations|length)}' <<<"$resp")"
ok "首条引用：$(jq -c '.data.assistantMessage.citations[0]|{chunkId,docId,title,heading,url,publishedAt,score,snippet:(.snippet[0:40])}' <<<"$resp")"

resp="$(request POST /api/admin/fault-injection "$ADMIN" '{"fault":"LLM_ERROR","enabled":false}')"
expect_code "$resp" 0 "关闭故障注入"
ok "关闭故障注入：$(jq -c '.data' <<<"$resp")"

say "5. 转人工 → 坐席接管 → 人工代回 → 消息查询 → 用户反馈"
resp="$(request POST "/api/chat/sessions/$SESSION_ID/handoff" "$USER")"
expect_code "$resp" 0 "转人工"
ok "转人工：$(jq -c '.data' <<<"$resp")"

resp="$(request GET '/api/chat/sessions?status=WAITING_HUMAN&page=1&size=5' "$AGENT")"
expect_code "$resp" 0 "待接管队列"
ok "WAITING_HUMAN 队列 total=$(jq -r '.data.total' <<<"$resp")，首条=$(jq -c '.data.list[0]|{id,title,status,ownerName}' <<<"$resp")"

resp="$(request POST "/api/chat/sessions/$SESSION_ID/takeover" "$AGENT")"
expect_code "$resp" 0 "接管会话"
ok "接管：$(jq -c '.data' <<<"$resp")"

resp="$(request POST /api/admin/fault-injection "$ADMIN" '{"fault":"RETRIEVAL_EMPTY","enabled":true}')"
expect_code "$resp" 0 "开启 RETRIEVAL_EMPTY"
resp="$(request POST "/api/chat/sessions/$SESSION_ID/messages" "$AGENT" '{"content":"同学你好，这里是人工客服。请补充你的目标专业，我帮你核实。"}')"
expect_code "$resp" 0 "人工代回（降级兜底）"
ok "人工代回：$(jq -c '.data.userMessage' <<<"$resp")"
resp="$(request POST /api/admin/fault-injection "$ADMIN" '{"fault":"RETRIEVAL_EMPTY","enabled":false}')"
expect_code "$resp" 0 "关闭 RETRIEVAL_EMPTY"

resp="$(request GET "/api/chat/sessions/$SESSION_ID/messages?page=1&size=20" "$USER")"
expect_code "$resp" 0 "消息列表"
ok "消息条数=$(jq -r '.data.total' <<<"$resp")，角色序列=$(jq -r '[.data.list[].role]|join("→")' <<<"$resp")"

resp="$(request POST "/api/chat/messages/$ASSISTANT_ID/feedback" "$USER" '{"rating":"UP"}')"
expect_code "$resp" 0 "消息反馈"
ok "反馈：$(jq -c '.data' <<<"$resp")"

say "6. 工单：创建 → 列表 → 流转 OPEN→ASSIGNED→RESOLVED→CLOSED → 留痕"
resp="$(request POST /api/tickets "$USER" "{\"sessionId\":$SESSION_ID,\"title\":\"curl演示-转专业咨询\",\"content\":\"用户咨询转专业申请条件\",\"category\":\"学籍异动\",\"priority\":\"HIGH\"}")"
expect_code "$resp" 0 "创建工单"
TICKET_ID="$(jq -r '.data.id' <<<"$resp")"
ok "创建工单：$(jq -c '.data|{id,status,category,priority}' <<<"$resp")"

resp="$(request PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"ASSIGNED","remark":"坐席认领"}')"
expect_code "$resp" 0 "工单 OPEN→ASSIGNED"
ok "流转：$(jq -c '.data|{id,status,assigneeId:.ticket.assigneeId}' <<<"$resp")"
resp="$(request PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"RESOLVED","remark":"已答复"}')"
expect_code "$resp" 0 "工单 ASSIGNED→RESOLVED"
ok "流转：$(jq -c '.data|{id,status}' <<<"$resp")"
resp="$(request PATCH "/api/tickets/$TICKET_ID/status" "$SUPERVISOR" '{"targetStatus":"CLOSED","remark":"主管确认关闭"}')"
expect_code "$resp" 0 "工单 RESOLVED→CLOSED"
ok "流转：$(jq -c '.data|{id,status}' <<<"$resp")"

resp="$(request PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"ASSIGNED"}')"
expect_code "$resp" 40900 "非法流转 CLOSED→ASSIGNED"
ok "非法流转被拒：$(jq -r '.message' <<<"$resp")"

resp="$(request GET "/api/tickets/$TICKET_ID/history" "$USER")"
expect_code "$resp" 0 "工单留痕"
ok "留痕 $(jq -r '.data|length' <<<"$resp") 条：$(jq -c '[.data[]|{from,to,operator}]' <<<"$resp")"

resp="$(request GET '/api/tickets?page=1&size=5&priority=HIGH' "$AGENT")"
expect_code "$resp" 0 "工单列表"
ok "工单列表 total=$(jq -r '.data.total' <<<"$resp")"

say "7. 报表：知识库使用 + 模型用量（数字来自真实表，带 definition 口径）"
resp="$(request GET '/api/reports/knowledge-usage?days=30' "$SUPERVISOR")"
expect_code "$resp" 0 "知识用量报表"
ok "$(jq -c '.data|{periodDays,qaTotal,citationHitRate,noAnswerRate,satisfaction,avgResponseMs}' <<<"$resp")"
resp="$(request GET '/api/reports/model-usage?days=30' "$ADMIN")"
expect_code "$resp" 0 "模型用量报表"
ok "$(jq -c '.data|{periodDays,calls,p50Ms,p95Ms,promptTokens,completionTokens,estimatedCost,failures}' <<<"$resp")"

say "8. 管理：用户列表（无密码哈希）+ 审计日志 + 故障注入状态查询"
resp="$(request GET '/api/admin/users?page=1&size=10' "$ADMIN")"
expect_code "$resp" 0 "用户列表"
if jq -e '.data.list[0] | has("password")' <<<"$resp" >/dev/null; then
  fail "用户列表泄漏 password 字段"
fi
ok "用户总数=$(jq -r '.data.total' <<<"$resp")，字段=$(jq -c '.data.list[0]|keys' <<<"$resp")"

resp="$(request GET '/api/admin/audit-logs?action=LOGIN&page=1&size=3' "$ADMIN")"
expect_code "$resp" 0 "审计日志"
ok "LOGIN 审计 total=$(jq -r '.data.total' <<<"$resp")，最近一条=$(jq -c '.data.list[0]|{operator,action,targetType,createdAt}' <<<"$resp")"

resp="$(request GET /api/admin/fault-injection "$ADMIN")"
expect_code "$resp" 0 "故障注入状态"
ok "当前故障开关：$(jq -c '.data' <<<"$resp")"

if [[ "$REAL_LLM" == "1" ]]; then
  say "9. 真实 DeepSeek 问答（REAL_LLM=1）"
  resp="$(request POST /api/chat/sessions "$USER" '{"title":"真实问答演示"}')"
  expect_code "$resp" 0 "创建真实问答会话"
  REAL_SESSION_ID="$(jq -r '.data.id' <<<"$resp")"
  resp="$(request POST "/api/chat/sessions/$REAL_SESSION_ID/messages" "$USER" '{"content":"转专业需要满足什么条件？"}')"
  expect_code "$resp" 0 "真实问答"
  ok "答案：$(jq -r '.data.assistantMessage.content' <<<"$resp")"
  ok "元信息：$(jq -c '.data.assistantMessage|{confidence,needHuman,degraded,citationCount:(.citations|length)}' <<<"$resp")"
fi

say "演示完成：全部关键端点返回符合契约"
