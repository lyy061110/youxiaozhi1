// 统一响应与业务类型 —— 严格对齐 docs/api-contract.json（v1.2，25 条端点）

export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  traceId?: string
}

export type Role = 'ADMIN' | 'KB_EDITOR' | 'AGENT' | 'USER' | 'SUPERVISOR'

export interface LoginUser {
  id: number
  username: string
  nickname: string
  role: Role
}

export interface LoginResult {
  token: string
  expiresIn: number
  user: LoginUser
}

export interface PageResult<T> {
  total: number
  list: T[]
}

// ---------- 知识文档 ----------
export type DocStatus = 'PUBLISHED' | 'OFFLINE'

export interface DocSummary {
  id: number
  title: string
  sourceType: 'TXT' | 'MD' | 'PDF'
  status: DocStatus
  chunkCount: number
  businessCategory?: string | null
  businessPoint?: string | null
  effectivePeriod?: string | null
  sourceUrl?: string | null
  publishedAt?: string | null
  updatedAt?: string
}

export interface DocDetail extends DocSummary {
  uploader?: string | null
  parseError?: string | null
  createdAt?: string
}

// ---------- 会话与消息 ----------
export type SessionStatus = 'ACTIVE' | 'WAITING_HUMAN' | 'HUMAN_ACTIVE' | 'CLOSED'

export interface ChatSession {
  id: number
  title: string
  status: SessionStatus
  ownerId: number
  ownerName?: string | null
  agentId?: number | null
  agentName?: string | null
  updatedAt?: string
  messageCount?: number
}

/** POST /api/chat/sessions 请求体（title 可缺省，后端默认「新会话」） */
export interface CreateSessionInput {
  title?: string
}

/** POST /api/chat/sessions 响应（契约：{id,title,status,createdAt}） */
export interface CreateSessionResult {
  id: number
  title: string
  status: SessionStatus
  createdAt?: string
}

export interface Citation {
  chunkId: number
  docId: number
  title: string
  heading?: string | null
  snippet: string
  url?: string | null
  anchor?: string | null
  publishedAt?: string | null
  score?: number
}

export type MsgRole = 'USER' | 'ASSISTANT' | 'SYSTEM' | 'AGENT'
export type Confidence = 'high' | 'medium' | 'low' | null
export type Rating = 'UP' | 'DOWN' | null

export interface ChatMessage {
  id: number
  role: MsgRole
  content: string
  citations: Citation[]
  confidence?: Confidence
  needHuman?: boolean
  degraded?: boolean
  rating?: Rating
  createdAt?: string
}

export interface AskResult {
  userMessage: { id: number; content: string }
  assistantMessage: {
    id: number
    content: string
    citations: Citation[]
    confidence?: Confidence
    needHuman?: boolean
    degraded?: boolean
    noEvidence?: boolean
  }
}

// ---------- 工单 ----------
export type TicketStatus = 'OPEN' | 'ASSIGNED' | 'RESOLVED' | 'CLOSED' | 'REJECTED'
export type TicketPriority = 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT'

export interface Ticket {
  id: number
  title: string
  category?: string | null
  priority: TicketPriority
  status: TicketStatus
  assigneeId?: number | null
  creatorId: number
  sessionId?: number | null
  content?: string | null
  createdAt?: string
  updatedAt?: string
}

/** PATCH /api/tickets/{id}/status 响应内联 history 条目（时间字段为 at） */
export interface TicketHistoryItem {
  from?: string | null
  to: string
  operator: string
  at: string
  remark?: string | null
}

/** GET /api/tickets/{id}/history（契约 v1.1）：字段为 createdAt，非 at */
export interface TicketHistoryEntry {
  id: number
  from?: string | null
  to: string
  operator: string
  remark?: string | null
  createdAt: string
}

/** PATCH /api/tickets/{id}/status 响应（契约 v1.2：含最新整行 ticket） */
export interface TicketPatchResult {
  id: number
  status: TicketStatus
  ticket: Ticket
  history: TicketHistoryItem[]
}

export interface CreateTicketInput {
  sessionId?: number | null
  title: string
  category?: string
  priority: TicketPriority
  content?: string
}

// ---------- 报表 ----------
export interface KnowledgeUsage {
  periodDays: number
  qaTotal: number
  citationHitRate: number
  noAnswerRate: number
  satisfaction: number
  avgResponseMs: number
  definition: Record<string, string>
}

export interface ModelUsage {
  periodDays: number
  calls: number
  p50Ms: number
  p95Ms: number
  promptTokens: number
  completionTokens: number
  estimatedCost: number
  failures: number
  definition: Record<string, string>
}

// ---------- 管理 ----------
export interface AuditLog {
  id: number
  operator: string
  action: string
  targetType?: string | null
  targetId?: string | null
  detail?: string | null
  createdAt?: string
}

/** GET /api/admin/users（契约 v1.1，F15）：ADMIN 只读，不返回密码哈希 */
export interface AdminUser {
  id: number
  username: string
  nickname: string
  role: Role
  enabled: boolean
  createdAt: string
}

export type FaultType = 'LLM_TIMEOUT' | 'LLM_ERROR' | 'RETRIEVAL_EMPTY' | 'LLM_SLOW'

/** GET 无故障时后端返回 {fault: null, enabled: false}；POST 返回具体 fault */
export interface FaultState {
  fault: FaultType | null
  enabled: boolean
}
