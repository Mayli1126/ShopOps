import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { resetCartStoreForTests } from '@/stores/cartStore';
import { MallLayout } from './MallLayout';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    getCart: vi.fn(),
  },
}));

vi.mock('@/api/catalog', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/catalog')>();
  return {
    ...actual,
    catalogApi: {
      ...actual.catalogApi,
      listStores: vi.fn(),
    },
  };
});

import { catalogApi } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';

const catalogMock = vi.mocked(catalogApi);
const consumerMock = vi.mocked(consumerApi);

function renderLayout(entry: string) {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route element={<MallLayout />}>
          <Route path="/" element={<div>mall-home</div>} />
        </Route>
      </Routes>
    </MemoryRouter>,
  );
}

describe('MallLayout cart badge', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    resetCartStoreForTests();
    consumerMock.getCart.mockResolvedValue({
      store_id: 'store-1',
      items: [
        { id: 'item-1', sku_id: 'sku-1', quantity: 2, selected: true, valid: true },
        { id: 'item-2', sku_id: 'sku-2', quantity: 4, selected: false, valid: false },
      ],
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
    resetCartStoreForTests();
  });

  it('fetches cart for the URL store and displays valid quantity badge when authenticated', async () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'consumer', platform_role: 'NONE' },
    });
    const { container } = renderLayout('/?store_id=store-1');
    await waitFor(() => expect(consumerMock.getCart).toHaveBeenCalledWith('store-1'));
    await waitFor(() =>
      expect(container.querySelector('.ant-badge-count')?.textContent).toBe('2'),
    );
    expect(screen.getByTestId('cart-link')).toHaveAttribute('href', '/cart?store_id=store-1');
  });

  it('does not request or show badge without store context or authentication', async () => {
    const { container } = renderLayout('/');
    expect(container.querySelector('.ant-badge-count')).toBeNull();
    expect(consumerMock.getCart).not.toHaveBeenCalled();
  });

  it('aggregates valid cart quantity across all stores when authenticated without store_id', async () => {
    catalogMock.listStores.mockResolvedValueOnce({
      items: [
        { id: 'store-1', name: '店一', status: 'ACTIVE' },
        { id: 'store-2', name: '店二', status: 'ACTIVE' },
      ],
      total: 2,
      page: 1,
      page_size: 100,
    });
    consumerMock.getCart.mockImplementation(async (storeId) => ({
      store_id: storeId,
      items: [
        { id: `item-${storeId}`, sku_id: 'sku-1', quantity: storeId === 'store-1' ? 2 : 3, selected: true, valid: true },
      ],
    }));
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'consumer', platform_role: 'NONE' },
    });
    const { container } = renderLayout('/');
    await waitFor(() =>
      expect(container.querySelector('.ant-badge-count')?.textContent).toBe('5'),
    );
  });

  it('never renders an ops console link in the storefront header', () => {
    renderLayout('/');
    expect(screen.queryByText('运营端')).not.toBeInTheDocument();
    expect(screen.queryByText('商家工作台')).not.toBeInTheDocument();
    expect(screen.queryByText('平台管理端')).not.toBeInTheDocument();
  });
});
