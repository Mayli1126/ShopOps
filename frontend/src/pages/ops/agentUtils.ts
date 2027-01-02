import type { KnowledgeDocType, KnowledgeDocumentStatus } from '@/api/knowledge';
import type { MemoryStatus, MemoryType } from '@/api/memories';

export const RUN_STATUS_LABELS: Record<string, string> = {
  PENDING: '排队中',
  RUNNING: '执行中',
  WAITING_APPROVAL: '待审批',
  WAITING_CONFIRMATION: '待确认',
  WAITING_EVENT: '等待事件',
  VERIFYING: '校验中',
  RESUMING: '恢复中',
  SUCCEEDED: '已完成',
  FAILED: '执行失败',
  MANUAL: '需人工接管',
  CANCELLED: '已取消',
};

export const RUN_STATUS_COLORS: Record<string, string> = {
  PENDING: 'default',
  RUNNING: 'processing',
  WAITING_APPROVAL: 'orange',
  WAITING_CONFIRMATION: 'gold',
  WAITING_EVENT: 'cyan',
  VERIFYING: 'processing',
  RESUMING: 'processing',
  SUCCEEDED: 'success',
  FAILED: 'error',
  MANUAL: 'warning',
  CANCELLED: 'default',
};

export const TERMINAL_RUN_STATUSES = new Set(['SUCCEEDED', 'FAILED', 'MANUAL', 'CANCELLED']);

export function runStatusLabel(status?: string | null): string {
  if (!status) return '未知';
  return RUN_STATUS_LABELS[status] ?? status;
}

export function runStatusColor(status?: string | null): string {
  if (!status) return 'default';
  return RUN_STATUS_COLORS[status] ?? 'default';
}

export function isTerminalStatus(status?: string | null): boolean {
  return Boolean(status && TERMINAL_RUN_STATUSES.has(status));
}

export const EXECUTION_MODE_LABELS: Record<string, string> = {
  SINGLE: '单专家',
  MULTI: '多专家协作',
};

export function executionModeLabel(mode?: string | null): string {
  if (!mode) return '自动';
  return EXECUTION_MODE_LABELS[mode] ?? mode;
}

export const KNOWLEDGE_DOC_TYPE_LABELS: Record<KnowledgeDocType, string> = {
  POLICY: '平台/店铺政策',
  SOP: '运营 SOP',
  COMPLIANCE_RULE: '合规规则',
  MARKETING_RULE: '营销规则',
};

export const KNOWLEDGE_STATUS_LABELS: Record<KnowledgeDocumentStatus, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  ARCHIVED: '已归档',
};

export const KNOWLEDGE_STATUS_COLORS: Record<KnowledgeDocumentStatus, string> = {
  DRAFT: 'default',
  PUBLISHED: 'success',
  ARCHIVED: 'warning',
};

export const MEMORY_TYPE_LABELS: Record<MemoryType, string> = {
  STORE_PREFERENCE: '店铺偏好',
  BAD_CASE_NOTE: '错例复盘',
  SESSION_NOTE: '会话备忘',
};

export const MEMORY_STATUS_LABELS: Record<MemoryStatus, string> = {
  PROPOSED: '待审核',
  ACTIVE: '生效中',
  ARCHIVED: '已归档',
};

export const MEMORY_STATUS_COLORS: Record<MemoryStatus, string> = {
  PROPOSED: 'gold',
  ACTIVE: 'success',
  ARCHIVED: 'default',
};

export function formatMicrocents(value?: number | null): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) return '—';
  const cents = value / 10000;
  if (cents === 0) return '¥0.00';
  const yuan = cents / 100;
  if (yuan < 0.01) return `¥${yuan.toFixed(6)}`;
  return `¥${yuan.toFixed(4)}`;
}

export function formatLatency(ms?: number | null): string {
  if (typeof ms !== 'number' || !Number.isFinite(ms)) return '—';
  if (ms < 1000) return `${Math.round(ms)} ms`;
  return `${(ms / 1000).toFixed(2)} s`;
}

export function formatDateTime(value?: string | null): string {
  if (!value) return '—';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return date.toLocaleString('zh-CN', { hour12: false });
}

export function formatJson(value: unknown): string {
  if (value === null || value === undefined) return '—';
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}
