import { Alert, Button, Space } from 'antd';
import {
  getApprovalActionPermissions,
  selectedStoreRole,
  type ApprovalMode,
} from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';

export interface ApprovalActionButtonsProps {
  mode: ApprovalMode;
  status: string;
  requesterUserId?: string | null;
  /** Retained for compatibility; D21 CONFIRMATION allows any active store member. */
  allowedRoles?: StoreRole[];
  pending?: boolean;
  onApprove?: () => void;
  onConfirm?: () => void;
  onReject?: () => void;
  onRequestRevision?: () => void;
  onCancel?: () => void;
}

/**
 * Permission-aware actions for Approval/Confirmation cards (D16 + D21).
 * Platform admins never see business approval actions. Backend re-validates.
 */
export function ApprovalActionButtons({
  mode,
  status,
  requesterUserId,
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

  const permissions = getApprovalActionPermissions({
    mode,
    status,
    storeRole,
    platformRole,
    requesterUserId,
    currentUserId: user?.id ?? null,
  });

  const hasRowActions =
    permissions.canDecide ||
    permissions.canReject ||
    permissions.canRequestRevision ||
    permissions.canCancel;

  if (!permissions.isSelfApprovalBlocked && !hasRowActions) return null;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      {permissions.isSelfApprovalBlocked ? (
        <Alert
          type="warning"
          showIcon
          message="不能审批自己发起的申请"
          description="高风险 APPROVAL 必须由其他具备 STORE_ADMIN 或 APPROVER 角色的店铺成员审批；后端会再次校验。"
          data-testid="self-approval-blocked"
        />
      ) : null}
      {hasRowActions ? (
        <Space wrap data-testid="approval-actions">
          {permissions.canDecide ? (
            mode === 'APPROVAL' ? (
              <Button type="primary" disabled={pending} onClick={onApprove} autoInsertSpace={false}>
                批准
              </Button>
            ) : (
              <Button type="primary" disabled={pending} onClick={onConfirm} autoInsertSpace={false}>
                确认
              </Button>
            )
          ) : null}
          {permissions.canReject ? (
            <Button danger disabled={pending} onClick={onReject} autoInsertSpace={false}>
              拒绝
            </Button>
          ) : null}
          {permissions.canRequestRevision ? (
            <Button disabled={pending} onClick={onRequestRevision}>
              要求修改
            </Button>
          ) : null}
          {permissions.canCancel ? (
            <Button disabled={pending} onClick={onCancel} autoInsertSpace={false}>
              取消
            </Button>
          ) : null}
        </Space>
      ) : null}
    </Space>
  );
}
