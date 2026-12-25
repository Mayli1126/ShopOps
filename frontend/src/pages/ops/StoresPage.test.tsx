import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { StoresPage } from './StoresPage';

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

const baseStore = {
  id: 'store-1',
  owner_id: 'u-owner',
  name: '演示店铺',
  timezone: 'Asia/Shanghai',
  status: 'ACTIVE',
  store_type: 'DEMO' as const,
};

function setupAuth(role: 'STORE_ADMIN' | 'OPS' | 'CS' | 'APPROVER' | null, platform = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-owner', username: 'owner', platform_role: platform },
    stores: role
      ? [{ storeId: 'store-1', name: '演示店铺', role }]
      : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
    bootstrapError: null,
    logoutWarning: null,
    refreshMe: vi.fn(async () => ({
      user: { id: 'u-owner', username: 'owner', platform_role: platform },
      stores: role ? [{ store_id: 'store-1', name: '演示店铺', role }] : [],
    })),
    selectStore: vi.fn(),
  });
}

describe('StoresPage', () => {
  beforeEach(() => {
    resetAuthStoreForTests();
    vi.clearAllMocks();
    storeApiMock.list.mockResolvedValue({
      items: [baseStore],
      total: 1,
      page: 1,
      page_size: 100,
    });
    storeApiMock.get.mockResolvedValue(baseStore);
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('loads stores, merges /me roles, and shows edit only to STORE_ADMIN', async () => {
    setupAuth('STORE_ADMIN');
    render(<StoresPage />);
    expect(await screen.findByText('演示店铺')).toBeInTheDocument();
    expect(screen.getByTestId('edit-store-store-1')).toBeInTheDocument();
    expect(screen.getByTestId('create-store')).toBeInTheDocument();
  });

  it('keeps OPS read-only for store details', async () => {
    setupAuth('OPS');
    render(<StoresPage />);
    expect(await screen.findByText('演示店铺')).toBeInTheDocument();
    expect(screen.queryByTestId('edit-store-store-1')).not.toBeInTheDocument();
    expect(screen.getByText('只读')).toBeInTheDocument();
  });

  it('allows a no-store authenticated user to open the create flow', async () => {
    setupAuth(null);
    storeApiMock.list.mockResolvedValue({ items: [], total: 0, page: 1, page_size: 100 });
    const created = { ...baseStore, id: 'store-new', name: '新店铺' };
    storeApiMock.create.mockResolvedValue(created);
    storeApiMock.list
      .mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 100 })
      .mockResolvedValue({ items: [created], total: 1, page: 1, page_size: 100 });
    const refreshMe = useAuthStore.getState().refreshMe as ReturnType<typeof vi.fn>;
    refreshMe.mockResolvedValueOnce({
      user: { id: 'u-owner', username: 'owner', platform_role: 'NONE' },
      stores: [{ store_id: 'store-new', name: '新店铺', role: 'STORE_ADMIN' }],
    });
    render(<StoresPage />);
    expect(await screen.findByText('还没有可管理的店铺')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('empty-create-store'));
    fireEvent.change(screen.getByPlaceholderText('请输入店铺名称'), { target: { value: '新店铺' } });
    fireEvent.change(screen.getByPlaceholderText('留空由后端使用默认时区'), {
      target: { value: 'UTC' },
    });
    fireEvent.click(screen.getByTestId('store-submit'));

    await waitFor(() => expect(storeApiMock.create).toHaveBeenCalledTimes(1));
    const [body, key] = storeApiMock.create.mock.calls[0];
    expect(body).toEqual({ name: '新店铺', timezone: 'UTC' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    await waitFor(() => expect(useAuthStore.getState().selectStore).toHaveBeenCalledWith('store-new'));
  });

  it('edits store name/timezone for STORE_ADMIN and does not expose owner editing', async () => {
    setupAuth('STORE_ADMIN');
    storeApiMock.update.mockResolvedValue({ ...baseStore, name: '改名店铺', timezone: 'UTC' });
    render(<StoresPage />);
    expect(await screen.findByText('演示店铺')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('edit-store-store-1'));
    const nameInput = screen.getByDisplayValue('演示店铺');
    fireEvent.change(nameInput, { target: { value: '改名店铺' } });
    const timezoneInput = screen.getByDisplayValue('Asia/Shanghai');
    fireEvent.change(timezoneInput, { target: { value: 'UTC' } });
    expect(screen.queryByText(/owner 转让/)).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('store-submit'));
    await waitFor(() => expect(storeApiMock.update).toHaveBeenCalled());
    const [storeId, body, key] = storeApiMock.update.mock.calls[0];
    expect(storeId).toBe('store-1');
    expect(body).toEqual({ name: '改名店铺', timezone: 'UTC' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('stores-success')).toHaveTextContent('店铺已更新');
  });

  it('shows a recoverable error when store list loading fails', async () => {
    setupAuth('STORE_ADMIN');
    storeApiMock.list.mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }));
    render(<StoresPage />);
    expect(await screen.findByText('店铺列表加载失败')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /重试/ })).toBeInTheDocument();
  });

  it('blocks platform admin from the store management page', async () => {
    setupAuth('STORE_ADMIN', 'PLATFORM_ADMIN');
    render(<StoresPage />);
    expect(screen.getByText('平台管理员不进入店铺管理')).toBeInTheDocument();
    expect(storeApiMock.list).not.toHaveBeenCalled();
  });
});
