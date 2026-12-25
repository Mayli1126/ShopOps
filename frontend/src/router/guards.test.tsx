import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { buildOpsMenuItems, accessContextFromAuth } from '@/app/menu';
import { routeObjects } from '@/app/routes';
import {
  resetAuthStoreForTests,
  useAuthStore,
  type AuthState,
} from '@/auth/authStore';
import type { StoreMembership } from '@/types';

function setAuth(partial: Partial<AuthState>) {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-1', username: 'operator', platform_role: 'NONE' },
    stores: [],
    selectedStoreId: null,
    storeEpoch: 0,
    ...partial,
  });
}

function renderAt(path: string) {
  const router = createMemoryRouter(routeObjects, { initialEntries: [path] });
  const view = render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  );
  return { router, view };
}

describe('route guards and role menus', () => {
  beforeEach(() => {
    resetAuthStoreForTests();
    useAuthStore.setState({ status: 'anonymous' });
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    resetAuthStoreForTests();
  });

  it('redirects unauthenticated users to login with next path', async () => {
    const { router } = renderAt('/ops/products');
    await screen.findByRole('heading', { name: '登录' });
    expect(router.state.location.pathname).toBe('/login');
    expect(router.state.location.search).toContain('next=%2Fops%2Fproducts');
  });

  it('shows forbidden for an authenticated user without store membership', async () => {
    setAuth({ stores: [], selectedStoreId: null });
    renderAt('/ops/products');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
  });

  it('blocks OPS from platform-only eval but allows PLATFORM_ADMIN', async () => {
    setAuth({
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    const first = renderAt('/ops/eval');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
    first.view.unmount();

    setAuth({
      user: { id: 'admin-1', username: 'admin', platform_role: 'PLATFORM_ADMIN' },
      stores: [],
      selectedStoreId: null,
    });
    renderAt('/ops/eval');
    expect(await screen.findByRole('heading', { name: '评测' })).toBeInTheDocument();
    expect(screen.getByText('占位 · 待接后端', { selector: '.ant-tag' })).toBeInTheDocument();
  });

  it('does not show business approval pages to platform admin without store membership', async () => {
    setAuth({
      user: { id: 'admin-1', username: 'admin', platform_role: 'PLATFORM_ADMIN' },
      stores: [],
      selectedStoreId: null,
    });
    renderAt('/ops/approvals');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
  });

  it('renders placeholder marker for a permitted ops page and 404 for unknown route', async () => {
    setAuth({
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    const first = renderAt('/ops/products');
    expect(await screen.findByRole('heading', { name: '商品管理' })).toBeInTheDocument();
    expect(screen.getAllByText('占位 · 待接后端').length).toBeGreaterThan(0);
    first.view.unmount();

    renderAt('/not-a-real-page');
    expect(await screen.findByText(/404 · 页面不存在/)).toBeInTheDocument();
  });

  it('filters ops menu entries by role', () => {
    const stores: StoreMembership[] = [{ storeId: 'store-1', name: 'A', role: 'OPS' }];
    const opsMenu = buildOpsMenuItems(
      accessContextFromAuth({
        status: 'authenticated',
        user: { platform_role: 'NONE' },
        stores,
        selectedStoreId: 'store-1',
      }),
    );
    const opsKeys = opsMenu.flatMap((group) => group.children?.map((item) => item.key) ?? []);
    expect(opsKeys).toContain('/ops/products');
    expect(opsKeys).not.toContain('/ops/eval');

    const csMenu = buildOpsMenuItems(
      accessContextFromAuth({
        status: 'authenticated',
        user: { platform_role: 'NONE' },
        stores: [{ storeId: 'store-1', name: 'A', role: 'CS' }],
        selectedStoreId: 'store-1',
      }),
    );
    const csKeys = csMenu.flatMap((group) => group.children?.map((item) => item.key) ?? []);
    expect(csKeys).toContain('/ops/support');
    expect(csKeys).not.toContain('/ops/audit-logs');

    const adminMenu = buildOpsMenuItems(
      accessContextFromAuth({
        status: 'authenticated',
        user: { platform_role: 'PLATFORM_ADMIN' },
        stores: [],
        selectedStoreId: null,
      }),
    );
    const adminKeys = adminMenu.flatMap((group) => group.children?.map((item) => item.key) ?? []);
    expect(adminKeys).toContain('/ops/eval');
    expect(adminKeys).toContain('/ops/traces');
    expect(adminKeys).not.toContain('/ops/approvals');
    expect(adminKeys).not.toContain('/ops/products');
    expect(adminKeys).not.toContain('/ops/stores');
    expect(adminKeys).not.toContain('/ops/members');

    const ownerMenu = buildOpsMenuItems(
      accessContextFromAuth({
        status: 'authenticated',
        user: { platform_role: 'NONE' },
        stores: [{ storeId: 'store-1', name: 'A', role: 'STORE_ADMIN' }],
        selectedStoreId: 'store-1',
      }),
    );
    const ownerKeys = ownerMenu.flatMap((group) => group.children?.map((item) => item.key) ?? []);
    for (const key of [
      '/ops',
      '/ops/products',
      '/ops/inventory',
      '/ops/orders',
      '/ops/support',
      '/ops/ads',
      '/ops/anomalies',
      '/ops/flash-sales',
      '/ops/coupons',
      '/ops/approvals',
      '/ops/audit-logs',
      '/ops/agent',
      '/ops/traces',
      '/ops/knowledge',
      '/ops/memories',
      '/ops/stores',
      '/ops/members',
    ]) {
      expect(ownerKeys, key).toContain(key);
    }
    expect(ownerKeys).not.toContain('/ops/eval');
  });
});
