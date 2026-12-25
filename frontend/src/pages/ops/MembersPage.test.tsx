import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { MembersPage } from './MembersPage';

vi.mock('@/api/stores', () => ({
  storeApi: {
    list: vi.fn(),
    get: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    listMembers: vi.fn(),
    addMember: vi.fn(),
    updateMember: vi.fn(),
    removeMember: vi.fn(),
  },
}));

import { storeApi } from '@/api/stores';

const storeApiMock = vi.mocked(storeApi);

const CURRENT_ID = '11111111-1111-4111-8111-111111111111';
const OWNER_ID = '22222222-2222-4222-8222-222222222222';
const OPS_ID = '33333333-3333-4333-8333-333333333333';
const NEW_ID = '44444444-4444-4444-8444-444444444444';

const baseStore = {
  id: 'store-1',
  owner_id: CURRENT_ID,
  name: '演示店铺',
  timezone: 'Asia/Shanghai',
  status: 'ACTIVE',
  store_type: 'DEMO' as const,
};

function member(
  userId: string,
  role: 'STORE_ADMIN' | 'OPS' | 'CS' | 'APPROVER',
  status: 'ACTIVE' | 'DISABLED' = 'ACTIVE',
) {
  return { store_id: 'store-1', user_id: userId, role, status };
}

function setupAuth(role: 'STORE_ADMIN' | 'OPS' | 'CS' | 'APPROVER', platform = 'NONE', userId = CURRENT_ID) {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: userId, username: 'actor', platform_role: platform },
    stores: [{ storeId: 'store-1', name: '演示店铺', role }],
    selectedStoreId: 'store-1',
    storeEpoch: 0,
    bootstrapError: null,
    logoutWarning: null,
    refreshMe: vi.fn(async () => ({
      user: { id: userId, username: 'actor', platform_role: platform },
      stores: [{ store_id: 'store-1', name: '演示店铺', role }],
    })),
  });
}

function mockMembers(members = [member(CURRENT_ID, 'STORE_ADMIN'), member(OPS_ID, 'OPS')], store = baseStore) {
  storeApiMock.get.mockResolvedValue(store);
  storeApiMock.listMembers.mockResolvedValue({
    items: members,
    total: members.length,
    page: 1,
    page_size: 100,
  });
}

describe('MembersPage', () => {
  beforeEach(() => {
    resetAuthStoreForTests();
    vi.clearAllMocks();
    mockMembers();
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('shows management controls to STORE_ADMIN and protects the owner from demotion/removal', async () => {
    setupAuth('STORE_ADMIN');
    render(<MembersPage />);
    expect(await screen.findByTestId(`member-actions-${CURRENT_ID}`)).toBeInTheDocument();
    expect(screen.getByTestId('add-member')).toBeInTheDocument();

    const ownerActions = screen.getByTestId(`member-actions-${CURRENT_ID}`);
    expect(ownerActions.querySelector('.ant-select-disabled')).toBeTruthy();
    expect(within(ownerActions).getByRole('button', { name: /移\s*除/ })).toBeDisabled();
    expect(within(ownerActions).getByTestId(`blocked-${CURRENT_ID}`)).toHaveTextContent(
      '店铺 owner 不可转让、移除或降级',
    );

    const opsActions = screen.getByTestId(`member-actions-${OPS_ID}`);
    expect(opsActions.querySelector('.ant-select-disabled')).toBeFalsy();
    expect(within(opsActions).getByRole('button', { name: /禁\s*用/ })).toBeEnabled();
  });

  it('shows read-only member list to OPS/CS/APPROVER without management operations', async () => {
    setupAuth('OPS', 'NONE', OPS_ID);
    render(<MembersPage />);
    expect(await screen.findByText(OPS_ID)).toBeInTheDocument();
    expect(screen.queryByTestId('add-member')).not.toBeInTheDocument();
    expect(screen.queryByTestId(`member-actions-${OPS_ID}`)).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /移\s*除/ })).not.toBeInTheDocument();
    expect(screen.getByText(/当前页面为只读/)).toBeInTheDocument();
  });

  it('protects the last active STORE_ADMIN when they are not the owner', async () => {
    setupAuth('STORE_ADMIN', 'NONE', OPS_ID);
    const anotherStore = { ...baseStore, owner_id: OWNER_ID };
    mockMembers([member(CURRENT_ID, 'STORE_ADMIN')], anotherStore);
    render(<MembersPage />);
    const actions = await screen.findByTestId(`member-actions-${CURRENT_ID}`);
    expect(actions.querySelector('.ant-select-disabled')).toBeTruthy();
    expect(within(actions).getByRole('button', { name: /禁\s*用/ })).toBeDisabled();
    expect(within(actions).getByRole('button', { name: /移\s*除/ })).toBeDisabled();
    expect(within(actions).getByTestId(`blocked-${CURRENT_ID}`)).toHaveTextContent(
      '至少保留一个 STORE_ADMIN',
    );
  });

  it('adds a member with UUID validation, blocks self/duplicate, and sends an idempotency key', async () => {
    setupAuth('STORE_ADMIN');
    storeApiMock.addMember.mockResolvedValue(member(NEW_ID, 'OPS'));
    render(<MembersPage />);
    await screen.findByTestId('add-member');
    fireEvent.click(screen.getByTestId('add-member'));
    const input = screen.getByPlaceholderText('例如 123e4567-e89b-42d3-a456-426614174000');

    fireEvent.change(input, { target: { value: 'not-a-uuid' } });
    fireEvent.click(screen.getByTestId('member-submit'));
    expect(await screen.findByText('请输入合法的 UUID')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: CURRENT_ID } });
    fireEvent.click(screen.getByTestId('member-submit'));
    expect(await screen.findByText('不能把自己添加为成员')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: OPS_ID } });
    fireEvent.click(screen.getByTestId('member-submit'));
    expect(await screen.findByText('该用户已是本店成员')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: NEW_ID } });
    fireEvent.click(screen.getByTestId('member-submit'));
    await waitFor(() => expect(storeApiMock.addMember).toHaveBeenCalledTimes(1));
    const [storeId, body, key] = storeApiMock.addMember.mock.calls[0];
    expect(storeId).toBe('store-1');
    expect(body).toEqual({ user_id: NEW_ID, role: 'OPS' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
  });

  it('disables a member through PATCH and shows backend STATE_CONFLICT errors', async () => {
    setupAuth('STORE_ADMIN');
    render(<MembersPage />);
    const opsActions = await screen.findByTestId(`member-actions-${OPS_ID}`);
    fireEvent.click(within(opsActions).getByRole('button', { name: /禁\s*用/ }));
    await waitFor(() => expect(storeApiMock.updateMember).toHaveBeenCalled());
    expect(storeApiMock.updateMember.mock.calls[0][0]).toBe('store-1');
    expect(storeApiMock.updateMember.mock.calls[0][1]).toBe(OPS_ID);
    expect(storeApiMock.updateMember.mock.calls[0][2]).toEqual({ status: 'DISABLED' });

    storeApiMock.updateMember.mockRejectedValueOnce(
      new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }),
    );
    fireEvent.click(within(screen.getByTestId(`member-actions-${OPS_ID}`)).getByRole('button', { name: /禁\s*用/ }));
    expect(await screen.findByTestId(`member-error-${OPS_ID}`)).toHaveTextContent(
      '当前业务状态不允许该操作或非法状态转换',
    );
  });

  it('updates a member role through PATCH with a single role value', async () => {
    setupAuth('STORE_ADMIN');
    storeApiMock.updateMember.mockResolvedValue(member(OPS_ID, 'APPROVER'));
    render(<MembersPage />);
    await screen.findByTestId(`member-actions-${OPS_ID}`);
    fireEvent.mouseDown(screen.getByRole('combobox', { name: `角色-${OPS_ID}` }));
    fireEvent.click(await screen.findByText('APPROVER（审批人）'));
    await waitFor(() => expect(storeApiMock.updateMember).toHaveBeenCalledTimes(1));
    expect(storeApiMock.updateMember.mock.calls[0].slice(0, 3)).toEqual([
      'store-1',
      OPS_ID,
      { role: 'APPROVER' },
    ]);
  });

  it('removes a member after confirmation and refreshes list plus /me', async () => {
    setupAuth('STORE_ADMIN');
    const refreshMe = useAuthStore.getState().refreshMe as ReturnType<typeof vi.fn>;
    storeApiMock.removeMember.mockResolvedValue({ id: OPS_ID, status: 'ACCEPTED' });
    render(<MembersPage />);
    const opsActions = await screen.findByTestId(`member-actions-${OPS_ID}`);
    fireEvent.click(within(opsActions).getByRole('button', { name: /移\s*除/ }));
    fireEvent.click(await screen.findByRole('button', { name: '确认移除' }));
    await waitFor(() => expect(storeApiMock.removeMember).toHaveBeenCalledTimes(1));
    expect(storeApiMock.removeMember.mock.calls[0].slice(0, 2)).toEqual(['store-1', OPS_ID]);
    expect(await screen.findByTestId('members-success')).toHaveTextContent('成员已移除');
    await waitFor(() => expect(refreshMe).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(storeApiMock.listMembers).toHaveBeenCalledTimes(2));
  });

  it('blocks platform admin from member management', async () => {
    setupAuth('STORE_ADMIN', 'PLATFORM_ADMIN');
    render(<MembersPage />);
    expect(screen.getByText('平台管理员不进入成员管理')).toBeInTheDocument();
    expect(storeApiMock.listMembers).not.toHaveBeenCalled();
  });
});
