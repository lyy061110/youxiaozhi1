<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Clock, Plus, Refresh, Right, Search } from '@element-plus/icons-vue'
import { createTicket, listTickets, fetchTicketHistory, patchTicketStatus } from '@/api/tickets'
import type { Ticket, TicketHistoryEntry, TicketHistoryItem, TicketPriority, TicketStatus } from '@/api/types'
import { useAuth } from '@/store/auth'

const { hasRole } = useAuth()

const canTransition = () => hasRole('AGENT', 'SUPERVISOR')
const canCreate = () => hasRole('USER')

// ---------- 列表 ----------
const list = ref<Ticket[]>([])
const total = ref(0)
const loading = ref(false)
const query = reactive({
  page: 1,
  size: 10,
  status: '' as TicketStatus | '',
  priority: '',
  category: '',
})

async function load() {
  loading.value = true
  try {
    const data = await listTickets({ ...query })
    list.value = data.list
    total.value = data.total
  } catch {
    /* 统一错误出口已提示 */
  } finally {
    loading.value = false
  }
}

function onSearch() {
  query.page = 1
  load()
}
watch(() => [query.status, query.priority, query.category], onSearch)
watch(() => query.page, load)

// ---------- 状态流转 ----------
const LEGAL: Record<TicketStatus, { to: TicketStatus; label: string; type: 'primary' | 'success' | 'warning' | 'danger' | 'info' }[]> = {
  OPEN: [
    { to: 'ASSIGNED', label: '受理', type: 'primary' },
    { to: 'REJECTED', label: '驳回', type: 'danger' },
  ],
  ASSIGNED: [
    { to: 'RESOLVED', label: '解决', type: 'success' },
    { to: 'REJECTED', label: '驳回', type: 'danger' },
  ],
  RESOLVED: [{ to: 'CLOSED', label: '关闭', type: 'info' }],
  CLOSED: [],
  REJECTED: [],
}

const statusTag = (s: TicketStatus): { label: string; type: 'success' | 'warning' | 'primary' | 'info' | 'danger' } => {
  const map: Record<TicketStatus, { label: string; type: 'success' | 'warning' | 'primary' | 'info' | 'danger' }> = {
    OPEN: { label: '待处理', type: 'warning' },
    ASSIGNED: { label: '处理中', type: 'primary' },
    RESOLVED: { label: '已解决', type: 'success' },
    CLOSED: { label: '已关闭', type: 'info' },
    REJECTED: { label: '已驳回', type: 'danger' },
  }
  return map[s]
}

const priorityTag = (p: string) => ({
  LOW: { label: '低', type: 'info' as const },
  MEDIUM: { label: '中', type: 'primary' as const },
  HIGH: { label: '高', type: 'warning' as const },
  URGENT: { label: '紧急', type: 'danger' as const },
})[p] ?? { label: p, type: 'info' as const }

const actingId = ref<number | null>(null)
/** 本地累积的流转记录：PATCH 响应会带回 history */
const historyMap = reactive<Record<number, TicketHistoryItem[]>>({})

/**
 * 回退目标（演示非法流转）：后端状态机仅允许向前（OPEN→ASSIGNED→RESOLVED→CLOSED），
 * 点击回退一律返回 40900，由统一错误出口展示后端文案。
 */
const ROLLBACK: Partial<Record<TicketStatus, TicketStatus>> = {
  ASSIGNED: 'OPEN',
  RESOLVED: 'ASSIGNED',
  CLOSED: 'RESOLVED',
  REJECTED: 'OPEN',
}

// 流转确认对话框（支持 remark 备注，对齐 PATCH {targetStatus, remark}）
const actionDialog = ref(false)
const actionTarget = ref<{ row: Ticket; to: TicketStatus; label: string } | null>(null)
const remark = ref('')

function openTransition(row: Ticket, to: TicketStatus, label: string) {
  actionTarget.value = { row, to, label }
  remark.value = ''
  actionDialog.value = true
}

async function confirmTransition() {
  if (!actionTarget.value) return
  const { row, to } = actionTarget.value
  const ok = await transition(row, to, remark.value)
  if (ok) actionDialog.value = false
}

async function transition(row: Ticket, to: TicketStatus, note?: string): Promise<boolean> {
  actingId.value = row.id
  try {
    const res = await patchTicketStatus(row.id, to, note)
    historyMap[row.id] = res.history ?? []
    ElMessage.success(`#${row.id} 状态已更新为 ${statusTag(res.status).label}`)
    await load()
    return true
  } catch {
    // 40900 非法流转的后端 message 已由统一出口展示（【40900】…）
    return false
  } finally {
    actingId.value = null
  }
}

// ---------- 用户新建工单（USER） ----------
const createDialog = ref(false)
const createLoading = ref(false)
const createForm = reactive({
  title: '',
  category: '学籍异动',
  priority: 'MEDIUM' as TicketPriority,
  content: '',
})

function openCreate() {
  createForm.title = ''
  createForm.category = '学籍异动'
  createForm.priority = 'MEDIUM'
  createForm.content = ''
  createDialog.value = true
}

async function submitCreate() {
  if (!createForm.title.trim()) {
    ElMessage.warning('请填写工单标题')
    return
  }
  createLoading.value = true
  try {
    const t = await createTicket({
      title: createForm.title.trim(),
      category: createForm.category,
      priority: createForm.priority,
      content: createForm.content,
    })
    ElMessage.success(`工单 #${t.id} 创建成功（状态 ${t.status}）`)
    createDialog.value = false
    query.page = 1
    await load()
  } catch {
    /* 已提示 */
  } finally {
    createLoading.value = false
  }
}

// ---------- 历史 ----------
const historyDialog = ref(false)
const historyTicket = ref<Ticket | null>(null)
const historyLoading = ref(false)
const historyItems = ref<TicketHistoryItem[]>([])

async function openHistory(row: Ticket) {
  historyTicket.value = row
  historyItems.value = []
  historyDialog.value = true
  historyLoading.value = true
  try {
    // 契约 v1.1：完整留痕走 GET /api/tickets/{id}/history
    const entries = await fetchTicketHistory(row.id)
    historyItems.value = entries.map((e: TicketHistoryEntry) => ({
      from: e.from, to: e.to, operator: e.operator, remark: e.remark, at: e.createdAt,
    }))
  } catch {
    // 回退到本次会话内已产生的流转记录（PATCH 响应带回）
    historyItems.value = historyMap[row.id] ?? []
  } finally {
    historyLoading.value = false
  }
}

// 业务域 10 词（后端 TicketService.CATEGORIES 唯一词表）
const categories = [
  '学籍异动', '毕业与学位', '选课与课程', '考试与等级考', '成绩与认定',
  '教室与教材', '实践教学', '规章制度', '综合通知', '学校服务',
]

onMounted(load)
</script>

<template>
  <el-card shadow="never">
    <template #header>
      <div class="toolbar">
        <span class="page-title">工单台</span>
        <el-select v-model="query.status" placeholder="状态" clearable style="width: 120px">
          <el-option label="全部状态" value="" />
          <el-option label="待处理" value="OPEN" />
          <el-option label="处理中" value="ASSIGNED" />
          <el-option label="已解决" value="RESOLVED" />
          <el-option label="已关闭" value="CLOSED" />
          <el-option label="已驳回" value="REJECTED" />
        </el-select>
        <el-select v-model="query.priority" placeholder="优先级" clearable style="width: 110px">
          <el-option label="全部优先级" value="" />
          <el-option label="低" value="LOW" />
          <el-option label="中" value="MEDIUM" />
          <el-option label="高" value="HIGH" />
          <el-option label="紧急" value="URGENT" />
        </el-select>
        <el-select v-model="query.category" placeholder="分类" clearable style="width: 150px">
          <el-option label="全部分类" value="" />
          <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
        </el-select>
        <el-button type="primary" :icon="Search" @click="onSearch">查询</el-button>
        <el-button :icon="Refresh" circle @click="load" />
        <div class="spacer" />
        <el-button v-if="canCreate()" type="success" :icon="Plus" @click="openCreate">新建工单</el-button>
        <span v-if="!canTransition()" class="tip">当前角色仅可查看（状态流转需客服 / 质检主管）</span>
      </div>
    </template>

    <el-table v-loading="loading" :data="list" stripe>
      <el-table-column prop="id" label="工单号" width="80" />
      <el-table-column prop="title" label="标题" min-width="200" show-overflow-tooltip />
      <el-table-column prop="category" label="分类" width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ row.category || '—' }}</template>
      </el-table-column>
      <el-table-column label="优先级" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="priorityTag(row.priority).type" size="small" effect="plain">
            {{ priorityTag(row.priority).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90" align="center">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status).type" size="small">
            {{ statusTag(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="sessionId" label="来源会话" width="90" align="center">
        <template #default="{ row }">
          <el-button v-if="row.sessionId" link type="primary" @click="$router.push('/chat')">
            #{{ row.sessionId }}
          </el-button>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column prop="createdAt" label="创建时间" width="150">
        <template #default="{ row }">{{ (row.createdAt || '').replace('T', ' ').slice(0, 16) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="360" align="center" fixed="right">
        <template #default="{ row }">
          <el-button size="small" :icon="Clock" @click="openHistory(row)">历史</el-button>
          <template v-if="canTransition()">
            <el-button
              v-for="t in LEGAL[row.status as TicketStatus]"
              :key="t.to"
              size="small"
              :type="t.type"
              :loading="actingId === row.id"
              @click="openTransition(row, t.to, t.label)"
            >{{ t.label }}</el-button>
            <el-tooltip
              v-if="ROLLBACK[row.status as TicketStatus]"
              content="状态机仅允许向前流转，回退将被后端拒绝（40900）"
              placement="top"
            >
              <el-button
                size="small"
                link
                type="info"
                :loading="actingId === row.id"
                @click="openTransition(row, ROLLBACK[row.status as TicketStatus]!, '回退')"
              >回退</el-button>
            </el-tooltip>
          </template>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty description="暂无工单" :image-size="80" />
      </template>
    </el-table>

    <div class="pager">
      <span class="total">共 {{ total }} 条</span>
      <el-pagination
        v-model:current-page="query.page"
        :page-size="query.size"
        :total="total"
        layout="prev, pager, next"
        background
      />
    </div>

    <!-- 工单历史 -->
    <el-dialog v-model="historyDialog" :title="`工单 #${historyTicket?.id ?? ''} 流转历史`" width="560px">
      <div v-loading="historyLoading">
        <el-timeline v-if="historyItems.length">
          <el-timeline-item
            v-for="(h, i) in historyItems"
            :key="h.at + i"
            :timestamp="(h.at || '').replace('T', ' ')"
            placement="top"
          >
            <el-card shadow="never" class="tl-card">
              <el-tag size="small" type="info" effect="plain">{{ h.from ?? '新建' }}</el-tag>
              <el-icon class="arrow"><Right /></el-icon>
              <el-tag size="small">{{ h.to }}</el-tag>
              <span class="operator">操作人：{{ h.operator }}</span>
              <div v-if="h.remark" class="remark">备注：{{ h.remark }}</div>
            </el-card>
          </el-timeline-item>
        </el-timeline>
        <el-empty
          v-else-if="!historyLoading"
          description="暂无流转记录"
          :image-size="70"
        />
      </div>
    </el-dialog>

    <!-- 状态流转确认（remark 可选） -->
    <el-dialog v-model="actionDialog" title="工单状态流转" width="440px">
      <template v-if="actionTarget">
        <div class="flow-line">
          <el-tag size="small" type="info" effect="plain">{{ actionTarget.row.status }}</el-tag>
          <el-icon class="arrow"><Right /></el-icon>
          <el-tag size="small">{{ actionTarget.to }}</el-tag>
          <span class="operator">（{{ actionTarget.label }}）#{{ actionTarget.row.id }}</span>
        </div>
        <el-form label-width="70px">
          <el-form-item label="备注">
            <el-input
              v-model="remark"
              type="textarea"
              :rows="3"
              maxlength="200"
              show-word-limit
              placeholder="可选，记录处理说明"
            />
          </el-form-item>
        </el-form>
      </template>
      <template #footer>
        <el-button @click="actionDialog = false">取消</el-button>
        <el-button
          type="primary"
          :loading="actingId === actionTarget?.row.id"
          @click="confirmTransition"
        >确认流转</el-button>
      </template>
    </el-dialog>

    <!-- 新建工单（USER） -->
    <el-dialog v-model="createDialog" title="新建工单" width="480px">
      <el-form :model="createForm" label-width="80px">
        <el-form-item label="标题" required>
          <el-input v-model="createForm.title" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item label="分类">
          <el-select v-model="createForm.category" style="width: 100%">
            <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>
        <el-form-item label="优先级">
          <el-radio-group v-model="createForm.priority">
            <el-radio-button value="LOW">低</el-radio-button>
            <el-radio-button value="MEDIUM">中</el-radio-button>
            <el-radio-button value="HIGH">高</el-radio-button>
            <el-radio-button value="URGENT">紧急</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="createForm.content" type="textarea" :rows="4" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialog = false">取消</el-button>
        <el-button type="primary" :loading="createLoading" @click="submitCreate">创建工单</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.page-title {
  font-weight: 600;
  font-size: 15px;
  margin-right: 6px;
}
.spacer {
  flex: 1;
}
.tip {
  color: #909399;
  font-size: 12px;
}
.pager {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 14px;
  margin-top: 14px;
}
.total {
  color: #909399;
  font-size: 13px;
}
.tl-card {
  padding: 0;
}
.arrow {
  margin: 0 6px;
  color: #909399;
}
.operator {
  margin-left: 10px;
  color: #606266;
  font-size: 13px;
}
.remark {
  margin-top: 6px;
  color: #909399;
  font-size: 12px;
  white-space: pre-wrap;
}
.flow-line {
  display: flex;
  align-items: center;
  margin-bottom: 14px;
  font-size: 13px;
}
</style>
