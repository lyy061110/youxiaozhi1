## 第 2 周 · 后端接口与测试交付

- **项目 2：优小智 · 校园智能客服与知识库系统**
- 本周主题：后端 REST 接口成型与测试体系
- 汇报：Team ChinaWarrios ／ 庞淞 刘泽宇 梁宇尧 ／ 软件工程 NIIT1 班
- 日期：2026-12-15

---

## 本周目标与完成情况（对齐课程阶段 2–3）

| 目标 | 计划交付 | 本周完成 | 状态 |
|---|---|---|---|
| 数据库与架构 | 复用既有表结构与语料 | 直接复用 `knowcache` 9 表 / 493 篇文档 / 3338 chunk | 完成 |
| 后端 REST 接口 | 契约 24 业务 + 1 查询口 | 25 条端点全部成型，统一响应与错误码 | 完成 |
| 检索问答闭环 | 混合检索 + 引用 + 降级 | 向量 top100 + FULLTEXT + RRF top6，四类故障注入 | 完成 |
| JUnit 测试 | 覆盖鉴权 / 状态机 / 回归 | 8 个测试类、35 个用例全部通过 | 完成 |
| 演示与文档 | 可复现的测试入口 | `demo-curl.sh` 一键演示 + `如何测试.md` | 完成 |

> 原则：先用真实数据库跑通核心链路，再用可复现测试把接口契约钉牢。

---

## 本周交付总览

| 交付物 | 位置 | 规模 / 内容 | 状态 |
|---|---|---|---|
| 后端源码 | `src/main/java/com/youxiaozhi` | 8 Controller / 9 Service / 25 端点 | 完成 |
| 测试代码 | `src/test/java/com/youxiaozhi` | 8 个测试类 / 35 个用例 | 全绿 |
| 接口契约 | `docs/api-contract.json` | v1.2：端点、错误码、角色矩阵 | 冻结 |
| 测试指南 | `docs/如何测试.md` | JUnit / 脚本 / 手动 curl 三种方式 | 完成 |
| 演示脚本 | `scripts/demo-curl.sh` | 9 步覆盖认证到报表全链路 | 通过 |

> 当前状态：后端可独立启动，`mvn test` 与 `demo-curl.sh` 均可复现；数据库直接复用，不重灌语料。

---

## 系统架构与核心请求链路

```mermaid
flowchart LR
  U[curl / 前端] --> G[AuthFilter<br/>JWT + 五角色]
  G --> K[知识库<br/>上传 / 发布 / 下线]
  G --> C[会话问答<br/>混合检索 + 引用 + 降级]
  G --> T[工单与人机协同<br/>转人工 / 接管 / 流转]
  K --> DB[(MariaDB knowcache<br/>VECTOR + FULLTEXT)]
  C --> DB
  T --> DB
  C --> M[DeepSeek LLM<br/>重试 → 抽取式兜底]
```
<!-- FALLBACK:
- 入口：curl / 前端 → Spring Boot :8090 → AuthFilter 统一 JWT 与五角色校验
- 知识库：上传 / 重解析 / 发布 / 下线，仅 PUBLISHED 文档参与检索
- 问答：向量召回 + FULLTEXT 关键词召回 → RRF 融合 top6 → DeepSeek 生成 → 引用校验
- 降级：无证据兜底 / 模型失败重试 1 次后抽取式兜底，引导转人工
- 数据层：MariaDB knowcache 9 表，VECTOR + FULLTEXT 原生双路检索
-->

---

## 后端模块完成矩阵（8 个模块）

| 模块 | 关键接口 / 能力 | 关键约束 | 状态 |
|---|---|---|---|
| 认证与安全 | `/api/auth/*`：登录、me、JWT、BCrypt | 未登录 40100；越权 40300 | 完成 |
| 知识库 | `/api/knowledge/*`：上传、重解析、发布、下线 | 仅 PUBLISHED 参与检索；重复操作 40900 | 完成 |
| RAG 问答 | 混合检索、引用补齐、置信度、降级 | 引用必须是本次召回子集 | 完成 |
| 人机协同 | 转人工、坐席接管、人工代回、反馈 | 状态机校验 + SYSTEM 留痕 | 完成 |
| 工单 | 创建、列表筛选、状态流转、留痕查询 | 非法流转 40900 且不落库 | 完成 |
| 报表 | 知识用量、模型用量 | 数字来自真实表，响应带 `definition` | 完成 |
| 管理 | 审计日志、用户列表、故障注入开关 | 用户列表绝不返回密码哈希 | 完成 |
| 工程能力 | 幂等 schema、CLI、traceId、审计 | `.env` 外置，密钥不入库 | 完成 |

---

## HTTP REST 端点矩阵（25 条）

| 模块 | 端点数 | 主要路径 | 权限要点 |
|---|---:|---|---|
| 认证 | 2 | `/api/auth/login`、`/api/auth/me` | 登录公开；me 登录即可 |
| 知识库 | 6 | `/api/knowledge/documents/*` | KB_EDITOR 写；全员读 |
| 会话/消息 | 7 | `/api/chat/sessions/*`、`messages/*` | USER 本人；AGENT 接管后 |
| 工单 | 4 | `/api/tickets`、`/{id}/status`、`/{id}/history` | USER 本人创建；AGENT 主管流转 |
| 报表 | 2 | `/api/reports/*`（两个报表） | SUPERVISOR / ADMIN |
| 管理 | 4 | `/api/admin/*`（审计/用户/故障注入） | 仅 ADMIN |

> 统一响应 `{code, message, data, traceId}`；错误码覆盖 40000 / 40100 / 40300 / 40400 / 40900 / 41300 / 50310。

---

## 鉴权、状态机与关键约束

| 约束 | 规则 | 验证方式 |
|---|---|---|
| 认证拦截 | 未登录 / 伪造 token → HTTP 401 + 40100 | `AuthAccessControlTest` |
| 角色与归属 | 角色不匹配或访问他人资源 → HTTP 403 + 40300 | 4 类越权 + 会话归属用例 |
| 文档状态机 | OFFLINE ⇄ PUBLISHED；重复发布/下线 40900 | `KnowledgePublishTest` |
| 会话状态机 | ACTIVE → WAITING_HUMAN → HUMAN_ACTIVE | 全生命周期用例 |
| 工单状态机 | OPEN → ASSIGNED → RESOLVED → CLOSED；OPEN/ASSIGNED → REJECTED | `TicketWorkflowTest` |
| 上传限制 | `.txt / .md / .pdf`，≤20MB；DOCX → 41300 | `ApiEndpointCoverageTest` |
| 故障注入 | LLM_TIMEOUT / LLM_ERROR / RETRIEVAL_EMPTY / LLM_SLOW | `ChatAnswerTest` |

> 下线文档只置 `chunk.published=0` 并保留向量；旧规定文档不参与检索，由 `SupersededRecallTest` 回归。

---

## 测试体系与结果（35 个用例全绿）

| 测试类 | 用例数 | 覆盖重点 | 结果 |
|---|---:|---|---|
| `AuthAccessControlTest` | 13 | 登录、401、4 类越权 403、统一响应与 traceId | 通过 |
| `ApiEndpointCoverageTest` | 7 | 文档上传/重解析、会话全生命周期、工单、报表、管理 | 通过 |
| `KnowledgePublishTest` | 3 | 重复发布 40900、chunk 标志翻转、OFFLINE 不被召回 | 通过 |
| `ChatAnswerTest` | 3 | 引用落库、故障开关、`RETRIEVAL_EMPTY` 降级 | 通过 |
| `TicketWorkflowTest` | 3 | 正常流转留痕、终态/跳级 40900 不落库 | 通过 |
| `SupersededRecallTest` | 2 | superseded 非 PUBLISHED 且检索 top5 全属 PUBLISHED | 通过 |
| `SchemaIdempotencyTest` | 2 | 9 表建表幂等、seed 重放无重复账号 | 通过 |
| `OnnxEmbeddingClientTest` | 2 | 1024 维、相关文本相似度显著更高 | 通过 |

---

## 测试执行方式（JUnit + curl）

**自动化测试**

- `mvn test`：MockMvc + 真实 `knowcache` 库 + `@Transactional` 自动回滚
- 凭据自动读取 `.env`，无需手动 source；不占用 8090 端口
- 覆盖认证越权、发布状态机、问答降级、旧规定不召回、工单流转

**curl 全链路演示**

- `./scripts/demo-curl.sh`：9 步覆盖认证、越权、文档、问答、工单、报表、管理
- 默认通过 `LLM_ERROR` 走抽取式降级，稳定可重复且不消耗真实模型
- `REAL_LLM=1 ./scripts/demo-curl.sh` 可追加真实 DeepSeek 问答

---

## curl 演示流程（9 步跑通核心闭环）

| 步骤 | 验证内容 | 预期结果 |
|---|---|---|
| 0 | 未登录访问 `/api/auth/me` | HTTP 401 + `40100` |
| 1 | 5 角色登录 + `/api/auth/me` | 返回 token 与角色信息 |
| 2 | USER 越权发布 / 查审计 / 改工单 | HTTP 403 + `40300` |
| 3 | 文档列表、详情、上传、重解析、发布、下线 | 状态机正确，重复发布 `40900` |
| 4 | 开启 `LLM_ERROR` → 建会话 → 提问 | 返回抽取式引用 + `degraded=true` |
| 5 | 转人工 → 查询队列 → 接管 → 代回 → 反馈 | 角色流转留痕，反馈写库 |
| 6 | 工单创建 → 三种流转 → 非法跳转 → 留痕 | 非法流转 `40900` 且不留痕 |
| 7 | 两个报表：知识用量 / 模型用量 | 真实聚合数字 + `definition` |
| 8 | 管理员用户列表 / 审计 / 故障状态 | 无密码哈希，筛选生效 |

---

## 数据复用与工程规范

| 规范 | 落地方式 | 验证 |
|---|---|---|
| 数据库复用 | 不重建、不重灌，直接使用 `knowcache` 9 表 | 493 篇文档 / 3338 chunk / 5 账号 |
| schema 幂等 | `CREATE TABLE IF NOT EXISTS` + `ALTER ... IF NOT EXISTS` + `INSERT IGNORE` | `SchemaIdempotencyTest` |
| 密钥外置 | `.env` 本地 600 权限，`.gitignore` 排除 | 仓库与文档不含口令 |
| 最小返回 | 用户列表列白名单，不 SELECT `password` | `ApiEndpointCoverageTest` |
| 全链路追溯 | traceId 写入 MDC、响应体与 `X-Trace-Id` | 错误响应一致性用例 |
| 真实指标 | 每次模型调用/失败/重试写 `model_call_log` | 报表来自真实表 |
| 可复现入口 | `docs/如何测试.md` + `scripts/demo-curl.sh` | 明早可直接 curl 演示 |

> 演示脚本创建的会话、工单、上传文档均带演示标记，测试指南提供定向清理 SQL，不误删语料。

---

## 本周问题与修正记录

| 问题 | 修正 | 结果 |
|---|---|---|
| 配置前缀迁移后 JWT 占位符仍指向旧前缀 | 统一调整为 `youxiaozhi.security.*` | Spring 上下文正常加载 |
| 测试误写 USER 归属 id 预期 | 改为查询 `sys_user` 真实 id 再断言 | 覆盖用例通过 |
| DOCX 拒绝状态码断言偏差 | 对齐契约 `41300 → HTTP 413` | 错误码契约一致 |
| 演示脚本产生临时业务数据 | 演示后按标题标记定向清理 | 行数恢复，不污染原库 |
| 模型超时/异常影响演示稳定性 | 重试 1 次后走抽取式兜底，保留引用 | 问答仍 200 + `degraded=true` |
| 向量召回候选偏少导致漏召回（原型经验） | 向量候选 top100，RRF 融合 top6 | 旧规定回归用例通过 |

> 原则：遇到接口契约、状态机或数据边界问题，先补测试固定行为，再修正实现。

---

## 下周计划与关注点

**下周重点**

- 前端 6 个页面（登录 / 问答 / 文档 / 工单 / 看板 / 管理）对接 25 条 REST 端点
- 演示彩排：固化 3 分钟讲解路径与故障注入展示顺序
- 准备 30+ 条中文问答评测样本，统计引用命中率与无答案率
- 系统设计文档、操作手册与答辩材料同步收尾

**风险与关注**

- 真实 LLM 延迟受网络影响，演示保留降级兜底路径
- 演示数据需与原有语料隔离标记，避免误删 493 篇语料
- 测试依赖本机 MariaDB 与本地 ONNX 模型文件，提交前先跑 `mvn test`

---

## 谢谢，请指正

- 项目 2：优小智 · 校园智能客服与知识库系统
- 第 2 周：后端 REST 接口、RAG 问答与测试体系
- 下周：前端联调 + 演示彩排 + 评测指标

> 汇报：Team ChinaWarrios ／ 庞淞 刘泽宇 梁宇尧 ／ 软件工程 NIIT1 班
