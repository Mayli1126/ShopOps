import { Alert, Button, Space } from 'antd';
import {
  canDecideApproval,
  selectedStoreRole,
  type ApprovalMode,
} from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';

export interface ApprovalActionButtonsProps {
  mode: ApprovalMode;
  status: string;
  requesterUserId?: string | null;
  allowedRoles?: StoreRole[];
  pending?: boolean;
  onApprove?: () => void;
  onConfirm?: () => void;
  onReject?: () => void;
  onRequestRevision?: () => void;
  onCancel?: () => void;
}

/**
 * Permission-aware skeleton for Approval cards (D16).
 * STORE_ADMIN / APPROVER may act on APPROVAL unless they are the requester.
 * Platform admins never see business approval actions. Backend re-validates.
 */
export function ApprovalActionButtons({
  mode,
  status,
  requesterUserId,
  allowedRoles,
  pending = false,
  onApprove,
  onConfirm,
  onReject,
  onRequestRevision,
  onCancel,
}: ApprovalActionButtonsProps) {
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformRole = user?.platform_role ?? null;

  if (status !== 'PENDING') return null;

  const isSelfApproval =
    mode === 'APPROVAL' &&
    Boolean(requesterUserId) &&
    Boolean(user?.id) &&
    requesterUserId === user?.id;

  const allowed = canDecideApproval({
    mode,
    storeRole,
    platformRole,
    requesterUserId,
    currentUserId: user?.id ?? null,
    allowedRoles,
  });

  if (!allowed) {
    if (platformRole === 'PLATFORM_ADMIN') return null;
    if (isSelfApproval) {
      return (
        <Alert
          type="warning"
          showIcon
          message="不能审批自己发起的申请"
          description="高风险 APPROVAL 必须由其他具备 STORE_ADMIN 或 APPROVER 角色的店铺成员审批；后端会再次校验。"
          data-testid="self-approval-blocked"
        />
      );
    }
    return null;
  }

  return (
    <Space wrap data-testid="approval-actions">
      {mode === 'APPROVAL' ? (
        <Button type="primary" disabled={pending} onClick={onApprove} autoInsertSpace={false}>
          批准
        </Button>
      ) : (
        <Button type="primary" disabled={pending} onClick={onConfirm} autoInsertSpace={false}>
          确认
        </Button>
      )}
      <Button danger disabled={pending} onClick={onReject} autoInsertSpace={false}>
        拒绝
      </Button>
      <Button disabled={pending} onClick={onRequestRevision}>
        要求修改
      </Button>
      <Button disabled={pending} onClick={onCancel} autoInsertSpace={false}>
        取消
      </Button>
    </Space>
  );
}
