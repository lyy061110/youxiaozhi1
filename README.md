# 优小智 · 校园智能客服与知识库系统

> 课程项目「基于大语言模型的智能客服与知识库系统」
> 全栈仓库：**后端** Spring Boot 3.5.16 + Java 17 + MariaDB 13（原生 `VECTOR` / `VECTOR INDEX` + `FULLTEXT` 混合检索）+ 本地 ONNX Embedding + DeepSeek；
> **前端** `frontend/` 为 Vue 3 + TypeScript + Vite + Element Plus（6 页面、五角色路由守卫）。

当前交付状态：**后端 25 条 HTTP REST 端点全部成型，前端 6 个页面可真实联调，55 个 JUnit 用例全绿；提供 curl 演示脚本与 147 条断言的全系统端到端测试脚本**。
数据库完全复用本机已建好的 `knowcache` 库（9 张表、493 篇清洗后文档、3338 个 chunk、5 个角色账号），无需重新导入语料。

---

## 一、开发进度

| 周次 | 主要工作 | 产出 |
|---|---|---|
| 第 1 周 | 需求分析、数据清洗方案、接口契约冻结 | 493 篇脱敏语料三态清洗（active 324 / superseded 47 / duplicate 122）、`docs/api-contract.json` v1.2（25 条端点）、9 表 schema |
| 第 2 周 | 后端骨架与核心业务实现 | JWT 五角色鉴权、统一响应/错误码/traceId、知识文档上传/解析/分块/向量化/发布下线状态机、会话问答 RAG + 引用校验 + 降级、转人工与坐席接管、工单状态机与留痕、报表、审计、故障注入 |
| 第 3 周 | 测试、联调与演示脚本 | 43 个 JUnit 用例（认证越权、登录失败限流、发布状态机、问答降级、旧规定不召回、工单流转、全端点覆盖、ONNX 向量）、curl 全链路演示脚本、本 README |
| 第 4 周（最终交付） | 前端落地、系统测试与总汇报 | Vue3+TS 前端 6 页面（契约对齐、mock 冒烟）、JUnit 扩充至 14 类 55 用例、`scripts/system-test.sh`（147 断言全通过）、`docs/系统测试报告.md`、最终整体 PPT |

> 更细的变更原因与讨论上下文记录在本地 git commit message 中。

---

## 二、技术架构

```
Vue3 前端（:5173 / preview :4173，/api 代理） / curl
   │ HTTP :8090
   ▼
Spring Boot 3.5.16
   ├─ controller/   8 个 Controller，统一返回 {code, message, data, traceId}
   ├─ security/     JWT(HS256, 2h) + AuthFilter 路径角色表 + @RequireRoles 注解双层校验
   ├─ service/      文档状态机、会话/消息/反馈、工单状态机、报表、上传
   ├─ parser/       TXT/MD 直读、PDF(PDFBox 3.0.4) 解析、标题层级分块(≤1000 字)
   ├─ rag/          ONNX Qwen3-Embedding-0.6B(1024维) + 向量召回(top100) + FULLTEXT 关键词召回 + RRF 融合 top6
   │                + Prompt 注入防护 + 引用校验 + 超时重试/抽取式兜底/无证据兜底
   ├─ llm/          DeepSeek 客户端、故障注入内存开关、model_call_log 真实落库
   └─ cli/          --ask / --search / --import-corpus / --stats-corpus（非 web 模式）
   ▼
MariaDB 13 (127.0.0.1:3306, 库 knowcache)
   ├─ knowledge_document / document_chunk（向量列 + HNSW + FULLTEXT）
   ├─ sys_user / chat_session / chat_message / service_ticket / ticket_history
   └─ model_call_log / operation_log
```

### 目录结构

```
youxiaozhi1/
├── pom.xml
├── .env.example                 # 模板；真实 .env 本地保存且被 git 忽略
├── docs/api-contract.json       # 接口契约 v1.2（25 条端点、错误码、角色矩阵、schema 要求）
├── docs/系统测试报告.md          # 全系统测试实测结果与复现说明
├── scripts/demo-curl.sh         # curl 全链路演示脚本
├── scripts/system-test.sh       # 系统级端到端测试脚本（后端 + 前端 + 契约）
├── frontend/                    # Vue3 + TS + Vite + Element Plus 前端
│   ├── src/api/                 # 请求层、类型、mock
│   ├── src/views/               # Login / Chat / Docs / Tickets / Dashboard / Admin
│   └── src/router/ store/ layout/
├── src/main/java/com/youxiaozhi/
│   ├── YouXiaoZhiApplication.java
│   ├── common/ config/ security/ controller/ service/ parser/ rag/ llm/ cli/
├── src/main/resources/
│   ├── application.yml          # 端口 8090、数据源、RAG/LLM 参数
│   └── schema.sql               # 9 表 + 幂等升级 + 5 角色 seed 账号
└── src/test/java/com/youxiaozhi/
    ├── api/ common/ security/ service/   # 接口、异常、CORS、限流、文档服务测试
    └── rag/OnnxEmbeddingClientTest.java
```

---

## 三、数据库复用说明

- 库名：`knowcache`（`jdbc:mariadb://127.0.0.1:3306/knowcache`），**直接复用现有数据**，不删除、不重建、不重新灌库。
- 启动时 `spring.sql.init.mode=always` 执行 `schema.sql`：全脚本幂等（`CREATE TABLE IF NOT EXISTS`、`ADD COLUMN IF NOT EXISTS`、`INSERT IGNORE`），重复执行不改变数据。
- 当前库内数据（联调时核对）：`knowledge_document` 493 篇（PUBLISHED 324 / OFFLINE 169），`document_chunk` 3338 条，5 个 seed 账号。
- 凭据放在仓库根目录 `.env`（权限建议 `chmod 600 .env`），模板见 `.env.example`，**不入库、不写入任何文档**。
- JUnit 用例全部 `@Transactional` 跑完自动回滚，用例自建数据自清，不污染演示数据。

---

## 四、环境与启动

| 依赖 | 版本 | 检查 |
|---|---|---|
| JDK | 17+ | `java -version` |
| Maven | 3.6+ | `mvn -v` |
| MariaDB | 13（支持 VECTOR） | `mariadb --version` |
| 模型 | `data/models/qwen3-embedding-0.6b/` | `model_int8.onnx` + `tokenizer.json` 等 |

### 1. 准备环境变量与模型目录

```bash
cd youxiaozhi1   # 仓库根目录（按实际克隆位置替换）
ls -l .env        # 不存在则复制 .env.example 填 DB_USER / DB_PASSWORD / DEEPSEEK_API_KEY
chmod 600 .env
ls data/models/qwen3-embedding-0.6b/   # 确认模型文件存在（本地为指向原型仓库的符号链接，已被 git 忽略）
```

### 2. 启动后端（默认端口 8090）

```bash
set -a; . ./.env; set +a
mvn -q -DskipTests package
java -jar target/youxiaozhi-0.1.0-SNAPSHOT.jar
# 或开发模式：mvn spring-boot:run
```

健康检查（公开，无需登录，进程存活探针；不访问数据库与模型）：

```bash
curl -i http://127.0.0.1:8090/api/health
# 返回 HTTP 200：{"code":0,"message":"ok","data":{"status":"UP"},"traceId":"..."}
```

登录态自检（未登录应返回 HTTP 401 + code 40100）：

```bash
curl -i http://127.0.0.1:8090/api/auth/me
```

> Embedding 模型懒加载：首次问答约 1~2 秒加载完成，不阻塞启动。
>
> 前端若不经 dev 代理、直接从其他端口访问后端，可设置 `CORS_ALLOWED_ORIGINS`（逗号分隔，支持 `http://localhost:*` 这类模式，如 `http://localhost:5173`）；默认留空 = 不开放跨域，行为与之前一致。

### 3. 启动前端（Vue3 + TS + Element Plus）

```bash
cd frontend
npm install          # 依赖安装（.npmrc 已配置镜像源）
npm run dev          # http://localhost:5173，代理 /api → 127.0.0.1:8090
# 或生产构建预览：
npm run build
npm run preview      # http://localhost:4173，同样代理 /api → 127.0.0.1:8090
```

前端 6 个页面：登录、智能问答、文档管理、工单台、数据看板、管理页；演示账号密码统一 `demo1234`，详见 `frontend/README.md`。

### 4. 运行 JUnit 测试

```bash
mvn test
```

预期：**55 tests, 0 failures, 0 errors, 0 skipped**（凭据自动读取 `.env`，连接真实 `knowcache` 库并事务回滚）。

### 5. 一键 curl 演示

后端启动后，在仓库根目录执行：

```bash
./scripts/demo-curl.sh
```

脚本依次演示：未登录 401 → 5 角色登录/`me` → 越权 403 → 文档列表/详情/上传/重解析/发布/重复发布 40900/下线 →
故障注入 + 会话问答（带回退引用）→ 转人工/接管/人工代回/消息列表/反馈 → 工单创建/列表/流转/非法流转 40900/留痕 →
两个报表 → 管理员用户列表/审计/故障注入状态查询。默认不消耗真实模型（走 `LLM_ERROR` 抽取式降级）。

如需额外演示真实 DeepSeek 生成（约 2~5 秒/次）：

```bash
REAL_LLM=1 ./scripts/demo-curl.sh
```

### 6. 全系统端到端测试

后端启动后执行（覆盖 25 端点半链路 + 前端构建/冒烟/静态预览，共 147 条断言，约 15 秒）：

```bash
./scripts/system-test.sh
# 仅后端排障：SKIP_FRONTEND=1 ./scripts/system-test.sh
```

实测结果详见 `docs/系统测试报告.md`。

---

## 五、HTTP REST 接口清单（25 条）

统一响应：成功 `{"code":0,"message":"ok","data":...,"traceId":"..."}`；失败 `data=null` 且 code 对应 HTTP 状态。
错误码：`40000` 参数/400、`40100` 未登录/401、`40300` 越权/403、`40400` 不存在/404、`40900` 状态机冲突/409、`41300` 文件不合规/413、`42900` 登录失败次数过多/429、`50310/50330` 依赖不可用/503。响应头 `X-Trace-Id` 与响应体 `traceId` 一致。

| 方法 | 路径 | 允许角色 | 说明 |
|---|---|---|---|
| POST | `/api/auth/login` | 公开 | BCrypt 校验，签发 JWT(2h)，写审计 LOGIN；同一用户名连续失败 5 次锁定 15 分钟，期间 42900（`LOGIN_MAX_FAILURES` / `LOGIN_WINDOW_SECONDS` 可调） |
| GET | `/api/auth/me` | 全部登录角色 | 当前用户信息 |
| POST | `/api/knowledge/documents` | KB_EDITOR | multipart 上传 `.txt/.md/.pdf`（≤20MB），默认 OFFLINE，失败落 parse_error 仍 200 |
| GET | `/api/knowledge/documents` | 全部登录角色 | 分页 `page,size,status,keyword,sort` |
| GET | `/api/knowledge/documents/{id}` | 全部登录角色 | 文档详情（chunkCount/分类/uploader/parseError） |
| POST | `/api/knowledge/documents/{id}/publish` | KB_EDITOR | OFFLINE→PUBLISHED，重复发布 40900 |
| POST | `/api/knowledge/documents/{id}/offline` | KB_EDITOR | PUBLISHED→OFFLINE，chunk.published=0 |
| POST | `/api/knowledge/documents/{id}/reparse` | KB_EDITOR | 重新分块+向量化，状态不变 |
| POST | `/api/chat/sessions` | USER | 新建会话（ACTIVE） |
| GET | `/api/chat/sessions` | 全部登录；USER/KB_EDITOR 仅本人 | 分页 + status 筛选，含 ownerName/agentName/messageCount |
| GET | `/api/chat/sessions/{id}/messages` | 本人 / AGENT / ADMIN / SUPERVISOR | 消息分页（id 升序），含 citations/rating |
| POST | `/api/chat/sessions/{id}/messages` | USER 本人 / AGENT(HUMAN_ACTIVE 代回) | RAG 问答，返回 userMessage + assistantMessage（引用/置信度/降级标记） |
| POST | `/api/chat/sessions/{id}/handoff` | USER(本人) | ACTIVE→WAITING_HUMAN，非 ACTIVE 40900 |
| POST | `/api/chat/sessions/{id}/takeover` | AGENT | WAITING_HUMAN→HUMAN_ACTIVE，重复接管 40900 |
| POST | `/api/chat/messages/{id}/feedback` | USER(本人 ASSISTANT 消息) | rating ∈ UP\|DOWN |
| POST | `/api/tickets` | USER | 创建工单，初始 OPEN，写留痕 |
| GET | `/api/tickets` | ADMIN / AGENT / SUPERVISOR；USER 仅本人 | 分页 + status/priority/category 筛选 |
| PATCH | `/api/tickets/{id}/status` | AGENT / SUPERVISOR | 合法流转 OPEN→ASSIGNED→RESOLVED→CLOSED，OPEN\|ASSIGNED→REJECTED；非法 40900 |
| GET | `/api/tickets/{id}/history` | ADMIN/AGENT/SUPERVISOR；USER 仅本人创建 | 完整状态留痕 |
| GET | `/api/reports/knowledge-usage` | SUPERVISOR / ADMIN | 问答量/引用命中率/无答案率/满意度/平均耗时 + definition |
| GET | `/api/reports/model-usage` | SUPERVISOR / ADMIN | calls/p50/p95/tokens/费用估算/failures + definition |
| GET | `/api/admin/audit-logs` | ADMIN | 审计日志分页 + action 筛选 |
| GET | `/api/admin/users` | ADMIN | 用户列表（绝不返回密码哈希）+ role 筛选 |
| POST | `/api/admin/fault-injection` | ADMIN | 开启/关闭故障：LLM_TIMEOUT / LLM_ERROR / RETRIEVAL_EMPTY / LLM_SLOW |
| GET | `/api/admin/fault-injection` | ADMIN | 查询当前故障开关状态 |

完整字段示例与口径见 `docs/api-contract.json`。

---

## 六、测试矩阵（14 个测试类 / 55 个 JUnit 用例 + 系统测试）

| 测试类 | 用例数 | 覆盖点 |
|---|---:|---|
| `api/AuthAccessControlTest` | 13 | 登录成功/失败、me、无 token/伪造 token 401、4 类越权 403、统一响应与 traceId、未知 API 404 |
| `api/KnowledgePublishTest` | 3 | 重复发布 40900、发布/下线 chunk 标志翻转、OFFLINE 文档不被召回/发布后可召回 |
| `api/ChatAnswerTest` | 3 | 引用结构与落库（LLM_ERROR 降级）、故障开关查询、RETRIEVAL_EMPTY 兜底 needHuman/noEvidence |
| `api/TicketWorkflowTest` | 3 | 工单正常流转全留痕/assignee、CLOSED→OPEN 40900、跳级 40900 不落库 |
| `api/SupersededRecallTest` | 2 | manifest 中 superseded 文档 SQL 非 PUBLISHED 且检索 top5 全为 PUBLISHED；active 对照组可召回 |
| `api/SchemaIdempotencyTest` | 2 | 9 表齐全且建表幂等、seed 重放不产生重复账号 |
| `api/ApiEndpointCoverageTest` | 7 | 文档列表/详情/上传/重解析、会话全生命周期（提问/反馈/handoff/takeover/代回/归属越权）、工单校验/筛选/驳回/留痕、报表口径与角色、管理员端点、登录边界 |
| `api/HealthControllerTest` | 2 | 公开健康检查端点 200 / code=0 / status=UP、无需登录 |
| `api/LoginRateLimitTest` | 1 | 连续 5 次错误登录后第 6 次返回 HTTP 429 + code 42900 |
| `common/GlobalExceptionHandlerTest` | 3 | 参数类型错误 40000、方法不支持 40000、非法 JSON 40000 且不回显内部细节 |
| `rag/OnnxEmbeddingClientTest` | 2 | 真实模型 1024 维、相关文本相似度显著高于无关文本 |
| `security/CorsConfigTest` | 5 | 可配置 CORS 白名单、通配 localhost、默认关闭、预检与非白名单来源 |
| `security/LoginAttemptLimiterTest` | 7 | 登录失败阈值锁定、锁定期后解锁、失败窗口过期、成功后清零、不同用户隔离、非法配置 |
| `service/DocumentServiceTest` | 2 | 文档查询/状态相关服务层规则 |

系统级端到端测试见 `scripts/system-test.sh` 与 `docs/系统测试报告.md`（实测 147 条断言全通过，含前端构建、mock 冒烟与 Chromium 登录页渲染）。

---

## 七、常用单条 curl 示例

```bash
BASE=http://127.0.0.1:8090

# 登录并取 token
TOKEN=$(curl -sS -X POST $BASE/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"user01","password":"demo1234"}' | jq -r .data.token)

# 新建会话
SID=$(curl -sS -X POST $BASE/api/chat/sessions \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"title":"测试会话"}' | jq -r .data.id)

# 提问（真实 DeepSeek + RAG）
curl -sS -X POST $BASE/api/chat/sessions/$SID/messages \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"content":"转专业怎么申请？"}' | jq .

# 管理员开故障注入（降级演示）
ADMIN=$(curl -sS -X POST $BASE/api/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"admin01","password":"demo1234"}' | jq -r .data.token)
curl -sS -X POST $BASE/api/admin/fault-injection \
  -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"fault":"RETRIEVAL_EMPTY","enabled":true}' | jq .
```

---

## 八、说明与边界

- 本项目为课程教学演示原型：仅使用脱敏模拟数据，不接真实生产系统。
- 上传类型仅支持 `.txt / .md / .pdf`（DOCX 明确拒绝，返回 41300）；上传文件 ≤ 20MB。
- 仅 `PUBLISHED` 文档的 chunk（`published=1`）参与向量/关键词检索；下线只置 `published=0`，保留向量。
- 故障注入状态存内存，重启即关闭；报表所有数字来自真实 `chat_message` / `model_call_log`，不手填。
- 前端位于 `frontend/`（Vue3 + TS + Element Plus，6 页），默认走真实后端（`USE_MOCK=false`），mock 模式仅用于无后端演示。
- 系统测试脚本每次运行会新增带唯一 `RUN_ID` 的测试文档/会话/工单与审计日志，不删除历史数据；长期反复执行需按报告说明清理 `系统测试%` 数据。
