import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { ApprovalActionButtons } from './ApprovalActionButtons';

function setActor(role: StoreRole | null, platformRole = 'NONE', userId = 'current-user'): void {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: userId, username: 'actor', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

describe('ApprovalActionButtons (D16)', () => {
  beforeEach(() => {
    resetAuthStoreForTests();
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('shows APPROVAL actions to STORE_ADMIN when they are not the requester', async () => {
    setActor('STORE_ADMIN');
    const onApprove = vi.fn();
    render(
      <ApprovalActionButtons
        mode="APPROVAL"
        status="PENDING"
        requesterUserId="requester-1"
        onApprove={onApprove}
      />,
    );
    expect(screen.getByTestId('approval-actions')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '批准' }));
    expect(onApprove).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: '拒绝' })).toBeInTheDocument();
  });

  it('allows self-approval for STORE_ADMIN owner and keeps cancel available', () => {
    setActor('STORE_ADMIN', 'NONE', 'same-user');
    render(
      <ApprovalActionButtons
        mode="APPROVAL"
        status="PENDING"
        requesterUserId="same-user"
      />,
    );
    expect(screen.queryByTestId('self-approval-blocked')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '批准' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
  });

  it('shows APPROVAL actions to APPROVER but blocks the requester', () => {
    setActor('APPROVER', 'NONE', 'approver-1');
    const { rerender } = render(
      <ApprovalActionButtons mode="APPROVAL" status="PENDING" requesterUserId="requester-1" />,
    );
    expect(screen.getByRole('button', { name: '批准' })).toBeInTheDocument();

    rerender(
      <ApprovalActionButtons mode="APPROVAL" status="PENDING" requesterUserId="approver-1" />,
    );
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
  });

  it('never renders business approval actions for platform admin', () => {
    setActor('STORE_ADMIN', 'PLATFORM_ADMIN', 'admin-1');
    render(
      <ApprovalActionButtons mode="APPROVAL" status="PENDING" requesterUserId="requester-1" />,
    );
    expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
  });

  it('shows CONFIRMATION actions to STORE_ADMIN', () => {
    setActor('STORE_ADMIN');
    const onConfirm = vi.fn();
    render(
      <ApprovalActionButtons
        mode="CONFIRMATION"
        status="PENDING"
        requesterUserId="requester-1"
        onConfirm={onConfirm}
      />,
    );
    expect(screen.getByRole('button', { name: '确认' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();
  });

  it('D21 allows any active store member to confirm CONFIRMATION including the requester', () => {
    setActor('OPS', 'NONE', 'ops-1');
    const { rerender } = render(
      <ApprovalActionButtons mode="CONFIRMATION" status="PENDING" requesterUserId="other-user" />,
    );
    expect(screen.getByRole('button', { name: '确认' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '拒绝' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '要求修改' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '取消' })).not.toBeInTheDocument();

    rerender(
      <ApprovalActionButtons mode="CONFIRMATION" status="PENDING" requesterUserId="ops-1" />,
    );
    expect(screen.getByRole('button', { name: '确认' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
  });

  it('shows cancel only to the requester on APPROVED states and hides terminal actions', () => {
    setActor('STORE_ADMIN', 'NONE', 'same-user');
    const { rerender } = render(
      <ApprovalActionButtons mode="APPROVAL" status="APPROVED" requesterUserId="same-user" />,
    );
    expect(screen.getByRole('button', { name: '取消' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '批准' })).not.toBeInTheDocument();

    rerender(
      <ApprovalActionButtons mode="APPROVAL" status="APPROVED" requesterUserId="requester-1" />,
    );
    expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();

    for (const status of [
      'EXECUTED',
      'EXECUTION_FAILED',
      'REJECTED',
      'REVISION_REQUESTED',
      'CANCELLED',
      'EXPIRED',
    ]) {
      rerender(
        <ApprovalActionButtons mode="APPROVAL" status={status} requesterUserId="requester-1" />,
      );
      expect(screen.queryByTestId('approval-actions')).not.toBeInTheDocument();
    }
  });

  it('hides cancel from non-requesters while keeping decision actions', () => {
    setActor('STORE_ADMIN');
    render(
      <ApprovalActionButtons mode="APPROVAL" status="PENDING" requesterUserId="requester-1" />,
    );
    expect(screen.getByRole('button', { name: '批准' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '取消' })).not.toBeInTheDocument();
  });
});
