import { isPlatformAdmin } from '@/auth/access';
import type {
  InspectionRequest,
  InspectionResult,
  Refund,
  RefundReasonCode,
  RefundStatus,
  RefundType,
  ReturnOrderStatus,
} from '@/api/types';
import type { StoreRole } from '@/types';

export const REFUND_STATUS_LABELS: Record<RefundStatus, string> = {
  PENDING_APPROVAL: '待审批',
  APPROVED: '已批准',
  AWAITING_RETURN: '待退货',
  INSPECTING: '质检中',
  REFUNDING: '退款处理中',
  SUCCEEDED: '退款成功',
  FAILED: '退款失败',
  REJECTED: '已拒绝',
  CANCELLED: '已取消',
};

export const REFUND_STATUS_COLORS: Record<RefundStatus, string> = {
  PENDING_APPROVAL: 'orange',
  APPROVED: 'blue',
  AWAITING_RETURN: 'gold',
  INSPECTING: 'cyan',
  REFUNDING: 'blue',
  SUCCEEDED: 'green',
  FAILED: 'red',
  REJECTED: 'default',
  CANCELLED: 'default',
};

export const REFUND_TYPE_LABELS: Record<RefundType, string> = {
  REFUND_ONLY: '仅退款',
  RETURN_REFUND: '退货退款',
  COMPENSATION: '补偿',
};

export const REFUND_REASON_LABELS: Record<RefundReasonCode, string> = {
  BUYER_REMORSE: '买家原因',
  QUALITY_ISSUE: '质量问题',
  WRONG_ITEM: '发错商品',
  LATE_DELIVERY: '延迟发货',
  MERCHANT_FAULT: '商家责任',
  OTHER: '其他',
};

export const RETURN_ORDER_STATUS_LABELS: Record<ReturnOrderStatus, string> = {
  CREATED: '待退货',
  IN_TRANSIT: '退货运输中',
  RECEIVED: '已收到退货',
  INSPECTING: '质检中',
  PASSED: '质检通过',
  FAILED: '质检失败',
  CANCELLED: '已取消',
};

export const INSPECTION_RESULT_LABELS: Record<InspectionResult, string> = {
  PASS: '质检通过',
  FAIL: '质检不通过',
};

export const REFUND_REQUEST_TYPE_OPTIONS: Array<{ value: 'REFUND_ONLY' | 'RETURN_REFUND'; label: string }> = [
  { value: 'REFUND_ONLY', label: REFUND_TYPE_LABELS.REFUND_ONLY },
  { value: 'RETURN_REFUND', label: REFUND_TYPE_LABELS.RETURN_REFUND },
];

export const REFUND_REASON_OPTIONS = (Object.keys(REFUND_REASON_LABELS) as RefundReasonCode[]).map(
  (value) => ({ value, label: REFUND_REASON_LABELS[value] }),
);

export const REFUND_STATUSES = Object.keys(REFUND_STATUS_LABELS) as RefundStatus[];
export const REFUND_TYPES = Object.keys(REFUND_TYPE_LABELS) as RefundType[];

export function refundStatusLabel(status: string): string {
  return REFUND_STATUS_LABELS[status as RefundStatus] ?? status;
}

export function refundStatusColor(status: string): string {
  return REFUND_STATUS_COLORS[status as RefundStatus] ?? 'default';
}

export function refundTypeLabel(type: string): string {
  return REFUND_TYPE_LABELS[type as RefundType] ?? type;
}

export function refundReasonLabel(code?: string | null): string {
  if (!code) return '未填写';
  return REFUND_REASON_LABELS[code as RefundReasonCode] ?? code;
}

export function returnOrderStatusLabel(status?: string | null): string {
  if (!status) return '—';
  return RETURN_ORDER_STATUS_LABELS[status as ReturnOrderStatus] ?? status;
}

export function inspectionResultLabel(result?: string | null): string {
  if (!result) return '—';
  return INSPECTION_RESULT_LABELS[result as InspectionResult] ?? result;
}

/** D24 consumer cancel rules. */
export function canCancelRefund(refund: Refund): boolean {
  if (refund.status === 'PENDING_APPROVAL') return true;
  return refund.status === 'AWAITING_RETURN' && refund.return_order?.status === 'CREATED';
}

/** D24 consumer return shipment rules. */
export function canSubmitReturnShipment(refund: Refund): boolean {
  return refund.status === 'AWAITING_RETURN' && refund.return_order?.status === 'CREATED';
}

const OPERATOR_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS', 'CS'];
const INSPECTION_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS'];
const MANUAL_CLOSE_ROLES: StoreRole[] = ['STORE_ADMIN', 'OPS', 'APPROVER'];

export function canOpsReturnReceived(
  refund: Refund,
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  if (isPlatformAdmin(platformRole) || !storeRole || !OPERATOR_ROLES.includes(storeRole)) return false;
  return (
    refund.status === 'AWAITING_RETURN' &&
    (refund.return_order?.status === 'CREATED' || refund.return_order?.status === 'IN_TRANSIT')
  );
}

export function canOpsInspection(
  refund: Refund,
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  if (isPlatformAdmin(platformRole) || !storeRole || !INSPECTION_ROLES.includes(storeRole)) return false;
  return refund.status === 'INSPECTING' && refund.return_order?.status === 'INSPECTING';
}

export function canOpsManualClose(
  refund: Refund,
  storeRole: StoreRole | null,
  platformRole?: string | null,
): boolean {
  if (isPlatformAdmin(platformRole) || !storeRole || !MANUAL_CLOSE_ROLES.includes(storeRole)) return false;
  return refund.status === 'REFUNDING' || refund.status === 'FAILED';
}

export const REFUND_REASON_TEXT_MAX_LENGTH = 512;
export const RETURN_TRACKING_NO_MAX_LENGTH = 128;
export const INSPECTION_NOTES_MAX_LENGTH = 2000;
export const MANUAL_CLOSE_REASON_MAX_LENGTH = 512;

export function parseInspectionEvidenceText(text: string): { evidence?: Record<string, unknown>; error?: string } {
  const trimmed = text.trim();
  if (!trimmed) return {};
  try {
    const parsed = JSON.parse(trimmed) as unknown;
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      return { error: '证据必须是 JSON 对象' };
    }
    return { evidence: parsed as Record<string, unknown> };
  } catch {
    return { error: '证据必须是合法的 JSON 对象' };
  }
}

export function buildInspectionRequest(
  result: InspectionResult,
  notes: string,
  evidenceText: string,
): { body?: InspectionRequest; error?: string } {
  const trimmedNotes = notes.trim();
  if (!trimmedNotes) return { error: '请填写质检备注' };
  if (trimmedNotes.length > INSPECTION_NOTES_MAX_LENGTH) {
    return { error: `质检备注不能超过 ${INSPECTION_NOTES_MAX_LENGTH} 个字符` };
  }
  const parsed = parseInspectionEvidenceText(evidenceText);
  if (parsed.error) return { error: parsed.error };
  return {
    body: {
      result,
      notes: trimmedNotes,
      ...(parsed.evidence ? { evidence: parsed.evidence } : {}),
    },
  };
}
