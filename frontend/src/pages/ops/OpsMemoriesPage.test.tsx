import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { OpsMemoriesPage } from './OpsMemoriesPage';

vi.mock('@/api/memories', () => ({
  memoriesApi: {
    list: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    remove: vi.fn(),
  },
}));

import { memoriesApi } from '@/api/memories';

const memoriesMock = vi.mocked(memoriesApi);

describe('OpsMemoriesPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'cs_user', platform_role: 'USER' },
      stores: [{ storeId: 'store-1', name: '演示店铺 01', role: 'CS' }],
      selectedStoreId: 'store-1',
    });
  });

  afterEach(() => {
    cleanup();
  });

  it('renders memories in read-only mode for CS role', async () => {
    memoriesMock.list.mockResolvedValue({
      items: [
        {
          memory_id: 'mem-1',
          store_id: 'store-1',
          memory_type: 'STORE_PREFERENCE',
          content: '大促期间优先保留主力 SKU 安全库存',
          source_type: 'MANUAL',
          source_id: 'ops:1',
          confidence: 0.9,
          status: 'ACTIVE',
          version: 1,
        },
      ],
      total: 1,
      page: 1,
      page_size: 10,
    });

    render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <OpsMemoriesPage />
      </MemoryRouter>,
    );

    expect(await screen.findByText('大促期间优先保留主力 SKU 安全库存')).toBeTruthy();
    expect(screen.getByText('生效中')).toBeTruthy();
    expect(screen.getByText('只读')).toBeTruthy();
    expect(screen.queryByRole('button', { name: /新增记忆/ })).toBeNull();
  });
});
