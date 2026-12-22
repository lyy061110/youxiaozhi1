#!/usr/bin/env bash
# 优小智 · 系统级端到端测试脚本（后端 + 数据库 + 接口契约 + 前端）
#
# 用法：
#   ./scripts/system-test.sh
#   BASE=http://127.0.0.1:8090 FRONTEND_PORT=4173 ./scripts/system-test.sh
#   SKIP_FRONTEND=1 ./scripts/system-test.sh      # 只跑后端（前端排障时用）
#
# 说明：
#   - 需要后端已在 BASE 启动；不会 kill 后端进程，也不会删除已有演示数据；
#   - 所有写入均带唯一时间戳 RUN_ID，仅新增不修改历史数据；
#   - 问答全程使用故障注入（LLM_ERROR / RETRIEVAL_EMPTY），不调用真实 LLM、不产生费用；
#   - 前端使用已有 node_modules，不联网安装依赖；自启动的 vite preview 由 trap 清理；
#   - 失败非零退出；输出 [PASS]/[FAIL] 与汇总统计。
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

BASE="${BASE:-http://127.0.0.1:8090}"
FRONTEND_PORT="${FRONTEND_PORT:-4173}"
PASS="${PASS:-demo1234}"
SKIP_FRONTEND="${SKIP_FRONTEND:-0}"
CURL_TIMEOUT="${CURL_TIMEOUT:-90}"

RUN_ID="$(date +%Y%m%d%H%M%S)-$$-$RANDOM"
TMP_DIR="$(mktemp -d /tmp/youxiaozhi-systest.XXXXXX)"
PREVIEW_PID=""
ADMIN=""

PASS_COUNT=0
FAIL_COUNT=0
declare -a FAILED_CASES=()

cleanup() {
  if [[ -n "$PREVIEW_PID" ]]; then
    kill "$PREVIEW_PID" 2>/dev/null || true
    wait "$PREVIEW_PID" 2>/dev/null || true
    PREVIEW_PID=""
  fi
  # 兜底：若中途失败，确保不把故障注入开关留在开启状态（状态存后端内存）
  if [[ -n "$ADMIN" && -z "${KEEP_FAULTS:-}" ]]; then
    for f in LLM_ERROR RETRIEVAL_EMPTY LLM_TIMEOUT LLM_SLOW; do
      curl -sS -m 5 -o /dev/null -X POST "$BASE/api/admin/fault-injection" \
        -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
        -d "{\"fault\":\"$f\",\"enabled\":false}" 2>/dev/null || true
    done
  fi
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

section() {
  printf '\n========== %s ==========\n' "$*"
}

ok() {
  PASS_COUNT=$((PASS_COUNT + 1))
  printf '[PASS] %s\n' "$*"
}

bad() {
  FAIL_COUNT=$((FAIL_COUNT + 1))
  FAILED_CASES+=("$1")
  printf '[FAIL] %s\n' "$*"
  if [[ -n "${2:-}" ]]; then
    printf '       详情: %s\n' "$2"
  fi
}

# 断言相等：assert_eq <描述> <期望> <实际>
assert_eq() {
  local desc="$1" expected="$2" actual="$3"
  if [[ "$expected" == "$actual" ]]; then
    ok "$desc"
  else
    bad "$desc" "期望=$expected 实际=$actual"
  fi
}

# 对当前 RESP 做 jq 断言：assert_jq <描述> <jq表达式> <期望输出>
assert_jq() {
  local desc="$1" expr="$2" expected="$3" actual
  actual="$(jq -r "$expr" <<<"$RESP" 2>/dev/null || echo '__JQ_ERROR__')"
  if [[ "$actual" == "$expected" ]]; then
    ok "$desc"
  else
    bad "$desc" "期望($expr)=$expected 实际=$actual"
  fi
}

# 对当前 RESP 做布尔断言：assert_jq_true <描述> <jq布尔表达式>
assert_jq_true() {
  local desc="$1" expr="$2"
  if jq -e "$expr" >/dev/null 2>&1 <<<"$RESP"; then
    ok "$desc"
  else
    bad "$desc" "jq 表达式未通过: $expr; body=$(head -c 400 <<<"$RESP")"
  fi
}

# api_call <METHOD> <PATH> <TOKEN|-> [JSON_BODY]
# 结果写入全局 HTTP_CODE / RESP
api_call() {
  local method="$1" path="$2" token="$3" body="${4:-}"
  local args=(-sS -m "$CURL_TIMEOUT" -o "$TMP_DIR/resp.json" -w '%{http_code}'
    -X "$method" "$BASE$path" -H 'Accept: application/json')
  if [[ "$token" != "-" ]]; then
    args+=(-H "Authorization: Bearer $token")
  fi
  if [[ -n "$body" ]]; then
    args+=(-H 'Content-Type: application/json' --data-binary "$body")
  fi
  HTTP_CODE="$(curl "${args[@]}" 2>"$TMP_DIR/curl.err")" || HTTP_CODE="000"
  RESP="$(cat "$TMP_DIR/resp.json" 2>/dev/null || true)"
}

# expect <描述> <期望HTTP> <期望code>（使用当前 HTTP_CODE / RESP）
expect() {
  local desc="$1" exp_http="$2" exp_code="$3"
  local got_code
  got_code="$(jq -r '.code // "no-code"' <<<"$RESP" 2>/dev/null || echo 'parse-error')"
  if [[ "$HTTP_CODE" == "$exp_http" && "$got_code" == "$exp_code" ]]; then
    ok "$desc (HTTP $HTTP_CODE / code $got_code)"
  else
    bad "$desc" "期望 HTTP $exp_http / code $exp_code，实际 HTTP $HTTP_CODE / code $got_code; body=$(head -c 500 <<<"$RESP")"
  fi
}

login_token() {
  local username="$1"
  api_call POST /api/auth/login - "$(jq -nc --arg u "$username" --arg p "$PASS" '{username:$u,password:$p}')"
  if [[ "$HTTP_CODE" == "200" && "$(jq -r '.code // ""' <<<"$RESP")" == "0" ]]; then
    jq -r '.data.token // empty' <<<"$RESP"
  else
    echo ""
  fi
}

upload_doc() { # <token> <file> <title>
  HTTP_CODE="$(curl -sS -m "$CURL_TIMEOUT" -o "$TMP_DIR/resp.json" -w '%{http_code}' \
    -X POST "$BASE/api/knowledge/documents" \
    -H "Authorization: Bearer $1" -H 'Accept: application/json' \
    -F "file=@$2" -F "title=$3" 2>"$TMP_DIR/curl.err")" || HTTP_CODE="000"
  RESP="$(cat "$TMP_DIR/resp.json" 2>/dev/null || true)"
}

set_fault() { # <fault> <true|false>
  api_call POST /api/admin/fault-injection "$ADMIN" "{\"fault\":\"$1\",\"enabled\":$2}"
}

# ---------------------------------------------------------------------------
section "0. 环境前置检查"
# ---------------------------------------------------------------------------
command -v curl >/dev/null 2>&1 || { echo "[FAIL] 缺少 curl"; exit 1; }
command -v jq >/dev/null 2>&1 || { echo "[FAIL] 缺少 jq"; exit 1; }
printf 'BASE=%s  FRONTEND_PORT=%s  RUN_ID=%s\n' "$BASE" "$FRONTEND_PORT" "$RUN_ID"

HTTP_CODE="$(curl -sS -m 5 -o "$TMP_DIR/health.json" -w '%{http_code}' "$BASE/api/health" 2>"$TMP_DIR/curl.err")" || HTTP_CODE="000"
RESP="$(cat "$TMP_DIR/health.json" 2>/dev/null || true)"
if [[ "$HTTP_CODE" != "200" || "$(jq -r '.code // ""' <<<"$RESP" 2>/dev/null)" != "0" ]]; then
  echo "[FAIL] 后端不可用：$BASE/api/health 返回 HTTP $HTTP_CODE body=$RESP"
  exit 1
fi
ok "后端可访问 $BASE/api/health (HTTP 200)"

# ---------------------------------------------------------------------------
section "1. 健康检查与认证 / 登录限流"
# ---------------------------------------------------------------------------
api_call GET /api/health -
expect "GET /api/health 返回 200 + code=0" 200 0
assert_jq "健康检查 data.status=UP" '.data.status' "UP"
assert_jq_true "健康检查响应含 traceId" '(.traceId // "") | length > 0'

api_call GET /api/auth/me -
expect "未登录访问 /api/auth/me 返回 401 + 40100" 401 40100
assert_jq_true "未登录响应 traceId 非空" '(.traceId // "") | length > 0'

api_call GET /api/auth/me "forged.invalid.token"
expect "伪造 token 访问 /api/auth/me 返回 401 + 40100" 401 40100

BAD_USER="st_nouser_${RUN_ID}"
api_call POST /api/auth/login - "{\"username\":\"$BAD_USER\",\"password\":\"wrongpass\"}"
expect "登录失败（不存在用户）返回 401 + 40100" 401 40100

# 独立唯一用户名连续失败 5 次，第 6 次应被限流
LIMIT_USER="st_limit_${RUN_ID}"
for i in 1 2 3 4 5; do
  api_call POST /api/auth/login - "{\"username\":\"$LIMIT_USER\",\"password\":\"wrongpass\"}"
  expect "限流测试第 $i 次失败返回 401 + 40100" 401 40100
done
api_call POST /api/auth/login - "{\"username\":\"$LIMIT_USER\",\"password\":\"wrongpass\"}"
expect "连续失败 5 次后第 6 次返回 429 + 42900" 429 42900

section "2. 5 角色登录与 /api/auth/me"
ADMIN="$(login_token admin01)"
EDITOR="$(login_token editor01)"
AGENT="$(login_token agent01)"
USER="$(login_token user01)"
SUPERVISOR="$(login_token supervisor01)"
assert_eq "admin01 登录成功拿到 token" "true" "$( [[ -n "$ADMIN" ]] && echo true || echo false )"
assert_eq "editor01 登录成功拿到 token" "true" "$( [[ -n "$EDITOR" ]] && echo true || echo false )"
assert_eq "agent01 登录成功拿到 token" "true" "$( [[ -n "$AGENT" ]] && echo true || echo false )"
assert_eq "user01 登录成功拿到 token" "true" "$( [[ -n "$USER" ]] && echo true || echo false )"
assert_eq "supervisor01 登录成功拿到 token" "true" "$( [[ -n "$SUPERVISOR" ]] && echo true || echo false )"
if [[ -z "$ADMIN" || -z "$EDITOR" || -z "$AGENT" || -z "$USER" || -z "$SUPERVISOR" ]]; then
  bad "5 角色登录" "至少一个角色 token 为空，无法继续"
  printf '\n汇总：总断言=%d 通过=%d 失败=%d\n' "$((PASS_COUNT + FAIL_COUNT))" "$PASS_COUNT" "$FAIL_COUNT"
  exit 1
fi
api_call GET /api/auth/me "$USER"
USER_ID="$(jq -r '.data.id // empty' <<<"$RESP")"

for pair in "admin01:$ADMIN:ADMIN" "editor01:$EDITOR:KB_EDITOR" "agent01:$AGENT:AGENT" \
            "user01:$USER:USER" "supervisor01:$SUPERVISOR:SUPERVISOR"; do
  IFS=':' read -r uname tok expected_role <<<"$pair"
  api_call GET /api/auth/me "$tok"
  expect "/api/auth/me ($uname) 返回 200 + code=0" 200 0
  assert_jq "/api/auth/me ($uname) username=$uname role=$expected_role" \
    '(.data.username + ":" + .data.role)' "$uname:$expected_role"
done

# ---------------------------------------------------------------------------
section "3. 角色越权校验（403 + 40300）"
# ---------------------------------------------------------------------------
api_call POST /api/knowledge/documents/1/publish "$USER"
expect "USER 发布文档被拒 403 + 40300" 403 40300

api_call GET /api/admin/audit-logs "$USER"
expect "USER 查审计日志被拒 403 + 40300" 403 40300

api_call PATCH /api/tickets/1/status "$USER" '{"targetStatus":"ASSIGNED"}'
expect "USER 改工单状态被拒 403 + 40300" 403 40300

api_call GET /api/reports/knowledge-usage "$USER"
expect "USER 查知识用量报表被拒 403 + 40300" 403 40300

api_call GET /api/reports/model-usage "$USER"
expect "USER 查模型用量报表被拒 403 + 40300" 403 40300

api_call GET /api/tickets "$EDITOR"
expect "KB_EDITOR 查工单列表被拒 403 + 40300" 403 40300

api_call GET /api/admin/users "$SUPERVISOR"
expect "SUPERVISOR 查用户列表被拒 403 + 40300" 403 40300

api_call POST /api/chat/sessions "$EDITOR" '{"title":"越权会话"}'
expect "KB_EDITOR 创建会话被拒 403 + 40300" 403 40300

# ADMIN 查用户列表：不含 password
api_call GET '/api/admin/users?page=1&size=20' "$ADMIN"
expect "ADMIN 查用户列表 200 + code=0" 200 0
assert_jq_true "用户列表 JSON 不含 password 字段/字符串" '((. | tostring) | test("password"; "i") | not)'
assert_jq_true "用户列表条目字段齐全且无 password 键" \
  '.data.list | length > 0 and all(.[]; has("id") and has("username") and has("role") and has("enabled") and (has("password") | not))'

# ---------------------------------------------------------------------------
section "4. 知识库：分页/详情/筛选/上传/重解析/发布/下线"
# ---------------------------------------------------------------------------
api_call GET '/api/knowledge/documents?page=1&size=3&status=PUBLISHED&sort=updatedAtDesc' "$USER"
expect "文档分页列表（PUBLISHED）返回 200 + code=0" 200 0
assert_jq_true "文档列表分页结构合理（total>=list.length，list<=3，全为 PUBLISHED）" \
  '(.data.total | type == "number") and (.data.total >= (.data.list | length)) and ((.data.list | length) >= 1) and ((.data.list | length) <= 3) and (.data.list | all(.[]; .status == "PUBLISHED"))'
DOC_ID="$(jq -r '.data.list[0].id // empty' <<<"$RESP")"
assert_eq "取到已有已发布文档 id" "true" "$( [[ -n "$DOC_ID" ]] && echo true || echo false )"

api_call GET "/api/knowledge/documents/$DOC_ID" "$USER"
expect "文档详情 GET /api/knowledge/documents/$DOC_ID 返回 200 + code=0" 200 0
assert_jq_true "文档详情字段齐全（id/title/status/chunkCount/uploader/updatedAt）" \
  '.data.id == ('"$DOC_ID"') and (.data.title | length > 0) and (.data.status | length > 0) and (.data.chunkCount | type == "number") and (.data | has("uploader")) and (.data | has("updatedAt"))'

# 上传唯一 TXT
ST_DOC_TITLE="系统测试文档-${RUN_ID}"
cat > "$TMP_DIR/systest.txt" <<EOF
# 系统测试文档 ${RUN_ID}

## 测试说明
本文档由 scripts/system-test.sh 自动生成，用于验证上传、重解析、发布与下线状态机。

## 办理流程
携带学生证前往办事大厅窗口提交材料，审核通过后领取回执。
EOF
upload_doc "$EDITOR" "$TMP_DIR/systest.txt" "$ST_DOC_TITLE"
expect "KB_EDITOR 上传唯一 TXT 返回 200 + code=0" 200 0
NEW_DOC_ID="$(jq -r '.data.id // empty' <<<"$RESP")"
assert_eq "上传文档状态为 OFFLINE 且类型 TXT" \
  "OFFLINE:TXT" "$(jq -r '(.data.status // "?") + ":" + (.data.sourceType // "?")' <<<"$RESP")"
assert_jq_true "上传文档 chunkCount>=1 且 parseError 为空" \
  '.data.chunkCount >= 1 and (.data.parseError == null)'

# 筛选 + 关键词分页
api_call GET "/api/knowledge/documents?page=1&size=5&status=OFFLINE&keyword=$(jq -rn --arg k "$ST_DOC_TITLE" '$k|@uri')" "$USER"
expect "文档关键词+状态筛选分页返回 200 + code=0" 200 0
assert_jq_true "关键词筛选命中新上传文档且状态为 OFFLINE" \
  '.data.total >= 1 and (.data.list | length >= 1) and (.data.list | all(.[]; .status == "OFFLINE")) and any(.data.list[]; .id == '"$NEW_DOC_ID"')'

# 重解析
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/reparse" "$EDITOR"
expect "重解析文档返回 200 + code=0" 200 0
assert_jq_true "重解析后 id 一致、chunkCount>=1、状态仍为 OFFLINE" \
  '.data.id == '"$NEW_DOC_ID"' and .data.chunkCount >= 1 and .data.status == "OFFLINE"'

# 发布
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/publish" "$EDITOR"
expect "发布文档 OFFLINE→PUBLISHED 返回 200 + code=0" 200 0
assert_jq "发布响应 status=PUBLISHED" '.data.status' "PUBLISHED"

# 重复发布 → 40900
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/publish" "$EDITOR"
expect "重复发布返回 409 + 40900" 409 40900

# 下线
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/offline" "$EDITOR"
expect "下线文档 PUBLISHED→OFFLINE 返回 200 + code=0" 200 0
assert_jq "下线响应 status=OFFLINE" '.data.status' "OFFLINE"

# 下线后再发布
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/publish" "$EDITOR"
expect "下线后再次发布返回 200 + code=0" 200 0
assert_jq "再次发布状态=PUBLISHED" '.data.status' "PUBLISHED"

# 详情确认状态
api_call GET "/api/knowledge/documents/$NEW_DOC_ID" "$USER"
expect "发布后查询详情返回 200 + code=0" 200 0
assert_jq_true "详情状态 PUBLISHED 且 chunkCount>=1" '.data.status == "PUBLISHED" and .data.chunkCount >= 1'

# 再次下线，避免测试文档留在检索语料中
api_call POST "/api/knowledge/documents/$NEW_DOC_ID/offline" "$EDITOR"
expect "测试文档收尾下线返回 200 + code=0" 200 0
assert_jq "收尾下线后 status=OFFLINE" '.data.status' "OFFLINE"

# 非法类型
printf 'fake docx content\n' > "$TMP_DIR/bad.docx"
upload_doc "$EDITOR" "$TMP_DIR/bad.docx" "系统测试-非法DOCX-${RUN_ID}"
expect "上传 .docx 非法类型返回 413 + 41300" 413 41300

# 过大文件（>20MB）
truncate -s 21M "$TMP_DIR/oversize.txt"
upload_doc "$EDITOR" "$TMP_DIR/oversize.txt" "系统测试-超大文件-${RUN_ID}"
expect "上传 21MB 超大文件返回 413 + 41300" 413 41300

# ---------------------------------------------------------------------------
section "5. RAG 问答（LLM_ERROR 抽取式降级 / RETRIEVAL_EMPTY 无证据兜底）"
# ---------------------------------------------------------------------------
set_fault LLM_ERROR true
expect "ADMIN 开启 LLM_ERROR 故障注入返回 200 + code=0" 200 0
assert_jq_true "开启后响应 fault=LLM_ERROR enabled=true" '.data.fault == "LLM_ERROR" and .data.enabled == true'
api_call GET /api/admin/fault-injection "$ADMIN"
expect "GET 故障注入状态返回 200 + code=0" 200 0
assert_jq_true "GET 状态与 POST 一致（LLM_ERROR / enabled=true）" '.data.fault == "LLM_ERROR" and .data.enabled == true'

ST_SESSION_TITLE="系统测试会话-${RUN_ID}"
api_call POST /api/chat/sessions "$USER" "{\"title\":\"$ST_SESSION_TITLE\"}"
expect "USER 新建会话返回 200 + code=0" 200 0
SESSION_ID="$(jq -r '.data.id // empty' <<<"$RESP")"
assert_jq_true "新会话状态 ACTIVE 且 id 非空" '.data.status == "ACTIVE" and (.data.id | type == "number")'

api_call POST "/api/chat/sessions/$SESSION_ID/messages" "$USER" '{"content":"转专业怎么申请？"}'
expect "LLM_ERROR 下提问“转专业怎么申请？”返回 200 + code=0" 200 0
assert_jq_true "assistantMessage 非空且 degraded=true" \
  '(.data.assistantMessage.content | type == "string" and length > 0) and .data.assistantMessage.degraded == true'
assert_jq_true "citations 非空且引用字段齐全（chunkId/docId/title/snippet/url/publishedAt/score）" \
  '(.data.assistantMessage.citations | length >= 1) and all(.data.assistantMessage.citations[]; has("chunkId") and has("docId") and has("title") and has("snippet") and has("url") and has("publishedAt") and has("score") and (.chunkId != null) and (.docId != null) and (.title | type == "string" and length > 0) and (.snippet | type == "string" and length > 0))'
assert_jq_true "首条引用 url 与 publishedAt 非空" \
  '(.data.assistantMessage.citations[0].url | type == "string" and length > 0) and (.data.assistantMessage.citations[0].publishedAt | type == "string" and length > 0)'
ASSISTANT_ID="$(jq -r '.data.assistantMessage.id // empty' <<<"$RESP")"
assert_eq "提问响应含 userMessage/assistantMessage id" "true" \
  "$( [[ -n "$ASSISTANT_ID" ]] && jq -e '.data.userMessage.id != null and .data.userMessage.content == "转专业怎么申请？"' <<<"$RESP" >/dev/null && echo true || echo false )"

set_fault LLM_ERROR false
expect "ADMIN 关闭 LLM_ERROR 故障注入返回 200 + code=0" 200 0
api_call GET /api/admin/fault-injection "$ADMIN"
assert_jq_true "关闭后 GET 状态 enabled=false" '.data.enabled == false'

# 写库可查：消息列表能查到刚写入的问答
api_call GET "/api/chat/sessions/$SESSION_ID/messages?page=1&size=20" "$USER"
expect "USER 查询本会话消息列表返回 200 + code=0" 200 0
assert_jq_true "消息列表含刚写入的 USER/ASSISTANT 消息且落库字段完整" \
  '.data.total >= 2 and any(.data.list[]; .role == "USER" and .content == "转专业怎么申请？") and any(.data.list[]; .id == '"${ASSISTANT_ID:-0}"' and .role == "ASSISTANT" and (.content | length > 0) and (.citations | length >= 1) and .degraded == true)'

# RETRIEVAL_EMPTY 无证据兜底
set_fault RETRIEVAL_EMPTY true
expect "ADMIN 开启 RETRIEVAL_EMPTY 返回 200 + code=0" 200 0
api_call GET /api/admin/fault-injection "$ADMIN"
assert_jq_true "GET 状态为 RETRIEVAL_EMPTY / enabled=true" '.data.fault == "RETRIEVAL_EMPTY" and .data.enabled == true'
api_call POST "/api/chat/sessions/$SESSION_ID/messages" "$USER" '{"content":"转专业怎么申请？"}'
expect "RETRIEVAL_EMPTY 下提问返回 200 + code=0（不调用真实 LLM）" 200 0
assert_jq_true "无证据兜底：needHuman=true、degraded=true、noEvidence=true、citations=[]、content 非空" \
  '.data.assistantMessage.needHuman == true and .data.assistantMessage.degraded == true and .data.assistantMessage.noEvidence == true and (.data.assistantMessage.citations | length == 0) and (.data.assistantMessage.content | type == "string" and length > 0)'
set_fault RETRIEVAL_EMPTY false
expect "ADMIN 关闭 RETRIEVAL_EMPTY 返回 200 + code=0" 200 0
api_call GET /api/admin/fault-injection "$ADMIN"
assert_jq_true "关闭 RETRIEVAL_EMPTY 后 GET enabled=false" '.data.enabled == false'

# ---------------------------------------------------------------------------
section "6. 人机协同：转人工 → 接管 → 人工代回 → 消息 → 反馈"
# ---------------------------------------------------------------------------
api_call POST "/api/chat/sessions/$SESSION_ID/handoff" "$USER"
expect "USER 转人工 ACTIVE→WAITING_HUMAN 返回 200 + code=0" 200 0
assert_jq "转人工后 status=WAITING_HUMAN" '.data.status' "WAITING_HUMAN"

api_call POST "/api/chat/sessions/$SESSION_ID/handoff" "$USER"
expect "非 ACTIVE 重复转人工返回 409 + 40900" 409 40900

api_call GET '/api/chat/sessions?status=WAITING_HUMAN&page=1&size=50' "$AGENT"
expect "AGENT 查询 WAITING_HUMAN 待接管列表返回 200 + code=0" 200 0
assert_jq_true "待接管列表可见本会话且全部为 WAITING_HUMAN" \
  '(.data.list | all(.[]; .status == "WAITING_HUMAN")) and (.data.list | any(.[]; .id == '"$SESSION_ID"'))'

api_call POST "/api/chat/sessions/$SESSION_ID/takeover" "$AGENT"
expect "AGENT 接管 WAITING_HUMAN→HUMAN_ACTIVE 返回 200 + code=0" 200 0
assert_jq_true "接管后 status=HUMAN_ACTIVE 且 agentId/agentName 非空" \
  '.data.status == "HUMAN_ACTIVE" and (.data.agentId != null) and (.data.agentName | type == "string" and length > 0)'

api_call POST "/api/chat/sessions/$SESSION_ID/takeover" "$AGENT"
expect "重复接管返回 409 + 40900" 409 40900

# 人工代回：注入 RETRIEVAL_EMPTY 防止调用真实 LLM
set_fault RETRIEVAL_EMPTY true
api_call POST "/api/chat/sessions/$SESSION_ID/messages" "$AGENT" '{"content":"同学你好，这里是人工客服，请补充目标专业。"}'
expect "AGENT 对 HUMAN_ACTIVE 会话人工代回返回 200 + code=0" 200 0
assert_jq_true "人工代回响应含 userMessage 与 assistantMessage" \
  '(.data.userMessage.content == "同学你好，这里是人工客服，请补充目标专业。") and (.data.assistantMessage.id != null) and (.data.assistantMessage.content | length > 0)'
set_fault RETRIEVAL_EMPTY false
expect "关闭人工代回期间的 RETRIEVAL_EMPTY 返回 200 + code=0" 200 0

api_call GET "/api/chat/sessions/$SESSION_ID/messages?page=1&size=50" "$USER"
expect "USER 查询消息列表返回 200 + code=0" 200 0
assert_jq_true "消息列表含 SYSTEM/AGENT/ASSISTANT/USER 四类角色" \
  '([.data.list[].role] | unique) as $roles | ($roles | index("SYSTEM") != null) and ($roles | index("AGENT") != null) and ($roles | index("ASSISTANT") != null) and ($roles | index("USER") != null)'
assert_jq_true "人工代回消息落库为 AGENT 且含人工回复内容" \
  'any(.data.list[]; .role == "AGENT" and .content == "同学你好，这里是人工客服，请补充目标专业。")'

api_call POST "/api/chat/messages/$ASSISTANT_ID/feedback" "$USER" '{"rating":"UP"}'
expect "USER 对 ASSISTANT 消息反馈 UP 返回 200 + code=0" 200 0
assert_jq "反馈响应 rating=UP 且消息 id 一致" '(.data.rating + ":" + (.data.id | tostring))' "UP:$ASSISTANT_ID"

api_call POST "/api/chat/messages/$ASSISTANT_ID/feedback" "$USER" '{"rating":"BAD"}'
expect "非法反馈 rating 返回 400 + 40000" 400 40000

# ---------------------------------------------------------------------------
section "7. 工单：创建 → ASSIGNED → RESOLVED → CLOSED → 留痕/筛选/校验"
# ---------------------------------------------------------------------------
ST_TICKET_TITLE="系统测试工单-${RUN_ID}"
api_call POST /api/tickets "$USER" "$(jq -nc --arg t "$ST_TICKET_TITLE" --argjson s "$SESSION_ID" \
  '{sessionId:$s,title:$t,content:"系统测试：转专业咨询未解决，需要人工跟进",category:"学籍异动",priority:"HIGH"}')"
expect "USER 创建工单（带 sessionId）返回 200 + code=0" 200 0
TICKET_ID="$(jq -r '.data.id // empty' <<<"$RESP")"
assert_jq_true "新建工单 status=OPEN、category=学籍异动、priority=HIGH、sessionId 正确" \
  '.data.status == "OPEN" and .data.category == "学籍异动" and .data.priority == "HIGH" and .data.sessionId == '"$SESSION_ID"''

api_call PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"ASSIGNED","remark":"坐席认领"}'
expect "AGENT 工单 OPEN→ASSIGNED（带 remark）返回 200 + code=0" 200 0
assert_jq_true "流转后 status=ASSIGNED、assigneeId 非空、内联 history 含 remark" \
  '.data.status == "ASSIGNED" and (.data.ticket.assigneeId != null) and (.data.ticket.status == "ASSIGNED") and any(.data.history[]; .to == "ASSIGNED" and .remark == "坐席认领" and has("at"))'

api_call PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"RESOLVED","remark":"已答复"}'
expect "AGENT 工单 ASSIGNED→RESOLVED 返回 200 + code=0" 200 0
assert_jq "流转后 status=RESOLVED" '.data.status' "RESOLVED"

api_call PATCH "/api/tickets/$TICKET_ID/status" "$SUPERVISOR" '{"targetStatus":"CLOSED","remark":"主管确认关闭"}'
expect "SUPERVISOR 工单 RESOLVED→CLOSED 返回 200 + code=0" 200 0
assert_jq "流转后 status=CLOSED" '.data.status' "CLOSED"

api_call PATCH "/api/tickets/$TICKET_ID/status" "$AGENT" '{"targetStatus":"ASSIGNED","remark":"非法回退"}'
expect "非法流转 CLOSED→ASSIGNED 返回 409 + 40900" 409 40900

api_call GET "/api/tickets/$TICKET_ID/history" "$USER"
expect "USER 查询本人创建工单 history 返回 200 + code=0" 200 0
assert_jq_true "history 共 4 条（创建 + 3 次流转）且字段含 createdAt/remark/operator/from/to" \
  '(.data | type == "array") and (.data | length == 4) and all(.data[]; has("id") and has("from") and has("to") and has("operator") and has("remark") and has("createdAt") and (.createdAt != null))'
assert_jq_true "history 流转顺序正确且备注/操作人落库" \
  '(.data | map(.to)) == ["OPEN","ASSIGNED","RESOLVED","CLOSED"] and .data[1].remark == "坐席认领" and .data[2].remark == "已答复" and .data[3].remark == "主管确认关闭" and (.data[1].operator | length > 0)'

api_call GET '/api/tickets?status=CLOSED&priority=HIGH&page=1&size=5' "$AGENT"
expect "AGENT 工单筛选分页（status/priority）返回 200 + code=0" 200 0
assert_jq_true "工单筛选分页结构合理且命中本工单、全部 CLOSED/HIGH" \
  '(.data.total >= 1) and ((.data.list | length) >= 1) and ((.data.list | length) <= 5) and (.data.list | all(.[]; .status == "CLOSED" and .priority == "HIGH"))'

api_call GET '/api/tickets?page=1&size=5' "$USER"
expect "USER 查询工单列表返回 200 + code=0" 200 0
assert_jq_true "USER 仅能查询本人创建工单" '(.data.list | length >= 1) and (.data.list | all(.[]; .creatorId == '"$USER_ID"'))'

api_call POST /api/tickets "$USER" '{"title":"非法分类工单","category":"不存在分类","priority":"HIGH"}'
expect "创建工单非法 category 返回 400 + 40000" 400 40000
api_call POST /api/tickets "$USER" '{"title":"非法优先级工单","category":"学籍异动","priority":"SUPER"}'
expect "创建工单非法 priority 返回 400 + 40000" 400 40000

# ---------------------------------------------------------------------------
section "8. 报表：knowledge-usage / model-usage"
# ---------------------------------------------------------------------------
api_call GET '/api/reports/knowledge-usage?days=7' "$SUPERVISOR"
expect "SUPERVISOR knowledge-usage 返回 200 + code=0" 200 0
assert_jq_true "knowledge-usage 字段齐全且 definition 非空" \
  '(.data | has("periodDays") and has("qaTotal") and has("citationHitRate") and has("noAnswerRate") and has("satisfaction") and has("avgResponseMs") and has("definition")) and (.data.definition | type == "object" and length >= 4) and (.data.qaTotal | type == "number" and . >= 0) and (.data.citationHitRate | type == "number" and . >= 0 and . <= 1) and (.data.noAnswerRate | type == "number" and . >= 0 and . <= 1) and (.data.satisfaction | type == "number" and . >= 0 and . <= 1) and (.data.avgResponseMs | type == "number" and . >= 0) and .data.periodDays == 7'

api_call GET '/api/reports/model-usage?days=7' "$ADMIN"
expect "ADMIN model-usage 返回 200 + code=0" 200 0
assert_jq_true "model-usage 字段齐全、definition 非空且数值合理" \
  '(.data | has("periodDays") and has("calls") and has("p50Ms") and has("p95Ms") and has("promptTokens") and has("completionTokens") and has("estimatedCost") and has("failures") and has("definition")) and (.data.definition | type == "object" and length >= 4) and (.data.calls | type == "number" and . >= 0) and (.data.p50Ms | type == "number" and . >= 0) and (.data.p95Ms | type == "number" and . >= 0) and (.data.p95Ms >= .data.p50Ms) and (.data.promptTokens | type == "number" and . >= 0) and (.data.completionTokens | type == "number" and . >= 0) and (.data.estimatedCost | type == "number" and . >= 0) and (.data.failures | type == "number" and . >= 0) and .data.periodDays == 7'

# ---------------------------------------------------------------------------
section "9. 管理：审计日志 / 用户筛选 / 故障注入状态机"
# ---------------------------------------------------------------------------
api_call GET '/api/admin/audit-logs?page=1&size=5' "$ADMIN"
expect "审计日志分页返回 200 + code=0" 200 0
assert_jq_true "审计日志分页结构合理、字段齐全" \
  '(.data.total | type == "number") and (.data.total >= (.data.list | length)) and ((.data.list | length) >= 1) and ((.data.list | length) <= 5) and (.data.list | all(.[]; has("id") and has("operator") and has("action") and has("targetType") and has("createdAt")))'

api_call GET '/api/admin/audit-logs?action=LOGIN&page=1&size=10' "$ADMIN"
expect "审计日志 action=LOGIN 筛选返回 200 + code=0" 200 0
assert_jq_true "action=LOGIN 筛选所有条目均为 LOGIN 且 total>=1" \
  '(.data.total >= 1) and (.data.list | length >= 1) and (.data.list | all(.[]; .action == "LOGIN"))'

api_call GET '/api/admin/users?role=USER&page=1&size=10' "$ADMIN"
expect "用户列表 role=USER 筛选返回 200 + code=0" 200 0
assert_jq_true "role 筛选所有条目 role=USER 且不含 password" \
  '(.data.list | length >= 1) and (.data.list | all(.[]; .role == "USER" and (has("password") | not))) and ((. | tostring) | test("password"; "i") | not)'

api_call GET '/api/admin/users?role=BADROLE' "$ADMIN"
expect "用户列表非法 role 返回 400 + 40000" 400 40000

# 故障注入 GET/POST 一致性 + 非法 fault + 最终关闭
api_call POST /api/admin/fault-injection "$ADMIN" '{"fault":"LLM_TIMEOUT","enabled":true}'
expect "POST 开启 LLM_TIMEOUT 返回 200 + code=0" 200 0
assert_jq_true "POST 响应 fault=LLM_TIMEOUT enabled=true" '.data.fault == "LLM_TIMEOUT" and .data.enabled == true'
api_call GET /api/admin/fault-injection "$ADMIN"
expect "GET 故障注入状态返回 200 + code=0" 200 0
assert_jq_true "GET 状态与 POST 一致（LLM_TIMEOUT / enabled=true）" '.data.fault == "LLM_TIMEOUT" and .data.enabled == true'
api_call POST /api/admin/fault-injection "$ADMIN" '{"fault":"NOT_A_FAULT","enabled":true}'
expect "非法 fault 返回 400 + 40000" 400 40000
api_call POST /api/admin/fault-injection "$ADMIN" '{"fault":"LLM_TIMEOUT","enabled":false}'
expect "POST 关闭 LLM_TIMEOUT 返回 200 + code=0" 200 0
api_call GET /api/admin/fault-injection "$ADMIN"
expect "最终 GET 故障注入状态返回 200 + code=0" 200 0
assert_jq_true "最终 /api/admin/fault-injection 为关闭状态（enabled=false）" '.data.enabled == false'

# ---------------------------------------------------------------------------
section "10. 前端：构建 / mock 冒烟 / preview 静态服务 / 登录页 / 代理"
# ---------------------------------------------------------------------------
if [[ "$SKIP_FRONTEND" == "1" ]]; then
  printf '[SKIP] SKIP_FRONTEND=1，跳过后端以外的前端测试\n'
else
  if [[ ! -d "$ROOT_DIR/frontend/node_modules" ]]; then
    bad "前端依赖存在" "未找到 frontend/node_modules（不执行 npm install）"
  else
    # 10.1 npm run build（vue-tsc + vite build）
    if (cd "$ROOT_DIR/frontend" && npm run build) >"$TMP_DIR/build.log" 2>&1; then
      ok "frontend npm run build（vue-tsc + vite build）成功"
      BUILD_SUMMARY="$(grep -E 'built in|modules transformed|dist/index.html' "$TMP_DIR/build.log" | tail -3 | tr '\n' ' ')"
      printf '       %s\n' "${BUILD_SUMMARY:-build ok}"
    else
      bad "frontend npm run build 失败" "见日志尾部"
      tail -30 "$TMP_DIR/build.log" | sed 's/^/       /'
    fi

    # 10.2 npm run smoke:mock
    if (cd "$ROOT_DIR/frontend" && npm run smoke:mock) >"$TMP_DIR/smoke.log" 2>&1; then
      ok "frontend npm run smoke:mock 通过"
      SMOKE_SUMMARY="$(grep -cE '^\s*ok\s' "$TMP_DIR/smoke.log" || true)"
      printf '       mock smoke 通过检查数: %s；尾部: %s\n' "${SMOKE_SUMMARY:-?}" "$(tail -1 "$TMP_DIR/smoke.log")"
    else
      bad "frontend npm run smoke:mock 失败" "见日志尾部"
      tail -30 "$TMP_DIR/smoke.log" | sed 's/^/       /'
    fi

    # 10.3 启动 vite preview（独立子进程，trap 清理）
    if [[ ! -f "$ROOT_DIR/frontend/dist/index.html" ]]; then
      bad "vite preview 前置" "frontend/dist/index.html 不存在"
    else
      (cd "$ROOT_DIR/frontend" && exec ./node_modules/.bin/vite preview --host 127.0.0.1 --port "$FRONTEND_PORT" --strictPort) \
        >"$TMP_DIR/preview.log" 2>&1 &
      PREVIEW_PID=$!

      READY=0
      for _ in $(seq 1 40); do
        if curl -sS -m 2 -o /dev/null "http://127.0.0.1:$FRONTEND_PORT/" 2>/dev/null; then
          READY=1
          break
        fi
        if ! kill -0 "$PREVIEW_PID" 2>/dev/null; then
          break
        fi
        sleep 0.5
      done

      if [[ "$READY" == "1" ]]; then
        ok "vite preview 在 127.0.0.1:$FRONTEND_PORT 启动成功"
      else
        bad "vite preview 启动失败" "$(tail -10 "$TMP_DIR/preview.log" | tr '\n' ' ')"
      fi

      if [[ "$READY" == "1" ]]; then
        # 首页 HTML
        HOME_CODE="$(curl -sS -m 5 -o "$TMP_DIR/index.html" -w '%{http_code}' "http://127.0.0.1:$FRONTEND_PORT/" || echo 000)"
        if [[ "$HOME_CODE" == "200" ]] && grep -q 'id="app"' "$TMP_DIR/index.html"; then
          ok "前端首页 HTML 可访问（HTTP 200，含 #app 挂载点）"
        else
          bad "前端首页 HTML 可访问" "HTTP $HOME_CODE; body=$(head -c 200 "$TMP_DIR/index.html")"
        fi

        # Vite 代理 /api/health → 后端
        PROXY_CODE="$(curl -sS -m 5 -o "$TMP_DIR/proxy-health.json" -w '%{http_code}' "http://127.0.0.1:$FRONTEND_PORT/api/health" || echo 000)"
        if [[ "$PROXY_CODE" == "200" ]] && jq -e '.code == 0 and .data.status == "UP"' "$TMP_DIR/proxy-health.json" >/dev/null 2>&1; then
          ok "vite preview 代理 /api/health 可访问后端（200 / code=0 / UP）"
        else
          bad "vite preview 代理 /api/health" "HTTP $PROXY_CODE; body=$(head -c 200 "$TMP_DIR/proxy-health.json")"
        fi

        # Chromium headless 登录页渲染
        if command -v chromium >/dev/null 2>&1; then
          if timeout 40 chromium --headless --no-sandbox --disable-gpu --disable-dev-shm-usage \
              --dump-dom --virtual-time-budget=8000 "http://127.0.0.1:$FRONTEND_PORT/#/login" \
              >"$TMP_DIR/dom.html" 2>"$TMP_DIR/chromium.err"; then
            if grep -q '优小智' "$TMP_DIR/dom.html" && grep -q '演示账号' "$TMP_DIR/dom.html"; then
              ok "chromium headless 登录页渲染出“优小智”“演示账号”关键词"
            else
              bad "chromium headless 登录页关键词校验" "DOM 中未同时找到“优小智”“演示账号”；DOM 长度=$(wc -c <"$TMP_DIR/dom.html")"
            fi
          else
            bad "chromium headless 渲染登录页失败" "$(tail -5 "$TMP_DIR/chromium.err" | tr '\n' ' ')"
          fi
        else
          printf '[SKIP] chromium 不可用，跳过登录页 headless DOM 校验\n'
        fi
      fi

      # 主动清理 preview 并验证进程退出
      if [[ -n "$PREVIEW_PID" ]]; then
        kill "$PREVIEW_PID" 2>/dev/null || true
        wait "$PREVIEW_PID" 2>/dev/null || true
        PREVIEW_PID=""
        sleep 0.5
        if curl -sS -m 2 -o /dev/null "http://127.0.0.1:$FRONTEND_PORT/" 2>/dev/null; then
          bad "preview 进程清理" "端口 $FRONTEND_PORT 仍有响应"
        else
          ok "preview 进程已清理（端口 $FRONTEND_PORT 不再响应）"
        fi
      fi
    fi
  fi
fi

# ---------------------------------------------------------------------------
section "汇总"
# ---------------------------------------------------------------------------
TOTAL=$((PASS_COUNT + FAIL_COUNT))
printf '总断言: %d  通过: %d  失败: %d\n' "$TOTAL" "$PASS_COUNT" "$FAIL_COUNT"
if [[ "$FAIL_COUNT" -gt 0 ]]; then
  printf '失败用例:\n'
  for c in "${FAILED_CASES[@]}"; do
    printf '  - %s\n' "$c"
  done
  exit 1
fi
printf 'ALL PASS\n'
