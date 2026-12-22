# 优小智 · 前端

Vue 3 + TypeScript + Vite + Element Plus 单页应用，对应后端仓库 `youxiaozhi1`（Spring Boot，默认端口 `8090`）。
接口契约见仓库根目录 `docs/api-contract.json`（v1.2，25 条端点）。

## 启动

```bash
cd frontend
npm install          # 依赖安装（.npmrc 已配置镜像源）
npm run dev          # 开发服务器 http://localhost:5173，代理 /api → http://127.0.0.1:8090
npm run build        # vue-tsc 类型检查 + vite 生产构建（输出 dist/）
npm run preview      # 预览构建产物 http://localhost:4173，同样代理 /api → 127.0.0.1:8090
npm run smoke:mock   # 仅 mock 数据层的冒烟校验（不访问后端）
```

启动前请先运行后端（见仓库根 README，`./scripts/start-server.sh` 或 `java -jar target/youxiaozhi-0.1.0-SNAPSHOT.jar`）。
开发/预览均通过 Vite 代理访问 `/api`，无需额外配置 CORS。

## 页面与角色

| 页面 | 路由 | 可见角色 | 说明 |
|---|---|---|---|
| 登录 | `/login` | 公开 | 演示账号一键填充，统一错误提示（含 40100 / 42900） |
| 智能问答 | `/chat` | 全部登录角色 | 会话列表/新建、提问与引用展示、反馈、转人工、坐席接管与人工代回、一键转工单 |
| 文档管理 | `/docs` | 全部登录角色 | 分页/筛选/详情；上传、发布、下线、重解析仅 `KB_EDITOR` |
| 工单台 | `/tickets` | `ADMIN` / `AGENT` / `USER` / `SUPERVISOR` | 列表筛选、新建（USER）、状态流转（AGENT/SUPERVISOR，支持备注）、流转历史 |
| 数据看板 | `/dashboard` | `SUPERVISOR` / `ADMIN` | 知识库使用 / 模型调用报表，展示后端 `definition` 口径 |
| 管理页 | `/admin` | `ADMIN` | 审计日志、只读用户列表、故障注入开关、演示账号 |

角色权限与后端 `security/AuthFilter.java` 及 `@RequireRoles` 保持一致；路由守卫对未登录/越权访问自动拦截。

## 演示账号（密码统一 `demo1234`）

| 用户名 | 角色 | 昵称 |
|---|---|---|
| `admin01` | `ADMIN` | 系统管理员 |
| `editor01` | `KB_EDITOR` | 知识库编辑 |
| `agent01` | `AGENT` | 客服专员 |
| `user01` | `USER` | 学生甲 |
| `supervisor01` | `SUPERVISOR` | 质检主管 |

## Mock 模式

默认走真实后端（`src/api/config.ts` 中 `USE_MOCK = false`）。后端未就绪时可改为 `true`，
所有请求由 `src/api/mock.ts` 本地模拟（数据存 `localStorage`，状态机/角色矩阵/错误码与真实后端对齐）。

## 目录

```
frontend/
├── index.html
├── vite.config.ts          # 5173 / 4173，代理 /api → 127.0.0.1:8090
├── scripts/mock-smoke.ts   # mock 冒烟脚本
└── src/
    ├── api/                # 请求封装、各模块接口、类型、mock
    ├── store/auth.ts       # 登录态（localStorage + 40100 同步清理）
    ├── router/index.ts     # 路由与角色守卫
    ├── layout/MainLayout.vue
    └── views/              # Login / Chat / Docs / Tickets / Dashboard / Admin
```
