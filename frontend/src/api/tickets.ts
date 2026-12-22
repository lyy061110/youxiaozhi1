import { http } from './request'
import type {
  CreateTicketInput, PageResult, Ticket, TicketHistoryEntry, TicketPatchResult, TicketStatus,
} from './types'

export type TicketQuery = {
  status?: TicketStatus | ''
  priority?: string
  category?: string
  page?: number
  size?: number
}

export function listTickets(params: TicketQuery) {
  return http.get<PageResult<Ticket>>('/api/tickets', params)
}

/** 契约：POST /api/tickets 返回完整工单行（TicketListItem） */
export function createTicket(input: CreateTicketInput) {
  return http.post<Ticket>('/api/tickets', input)
}

/** 契约：PATCH /api/tickets/{id}/status 请求体 {targetStatus, remark?}；响应 {id,status,ticket,history} */
export function patchTicketStatus(id: number, targetStatus: TicketStatus, remark?: string) {
  const body: { targetStatus: TicketStatus; remark?: string } = { targetStatus }
  if (remark && remark.trim()) body.remark = remark.trim()
  return http.patch<TicketPatchResult>(`/api/tickets/${id}/status`, body)
}

/** 契约 v1.1：GET /api/tickets/{id}/history（完整留痕，时间字段为 createdAt） */
export function fetchTicketHistory(id: number) {
  return http.get<TicketHistoryEntry[]>(`/api/tickets/${id}/history`)
}
