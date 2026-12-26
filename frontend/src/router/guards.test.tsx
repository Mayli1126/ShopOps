import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AppProviders } from '@/app/providers';
import { buildOpsMenuItems, accessContextFromAuth } from '@/app/menu';
import { routeObjects } from '@/app/routes';
import { opsProductsApi } from '@/api/opsProducts';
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

function okResponse(data: unknown): Response {
  return new Response(
    JSON.stringify({ code: 'OK', message: 'success', data, trace_id: 't', request_id: 'r' }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  );
}

function mockStorePagesFetch() {
  const fetchMock = vi.fn(async (input: string | URL | Request) => {
    const url = String(input);
    if (url.startsWith('/api/stores')) {
      return okResponse({ items: [], total: 0, page: 1, page_size: 100 });
    }
    if (url === '/api/auth/me') {
      return okResponse({
        user: { id: 'u-1', username: 'operator', platform_role: 'NONE' },
        stores: [],
      });
    }
    throw new Error(`unexpected request ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

describe('route guards and role menus', () => {
  beforeEach(() => {
    resetAuthStoreForTests();
    useAuthStore.setState({ status: 'anonymous' });
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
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

  it('allows a no-store authenticated user to access overview and create/manage stores', async () => {
    setAuth({ stores: [], selectedStoreId: null });
    mockStorePagesFetch();
    const { router } = renderAt('/ops');
    expect(await screen.findByText('尚未加入或创建店铺')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /创建\/管理店铺/ }));
    expect(await screen.findByRole('heading', { name: '店铺管理' })).toBeInTheDocument();
    expect(await screen.findByText('还没有可管理的店铺')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/ops/stores');
  });

  it('denies no-store users member/business pages and denies platform admins overview/store pages', async () => {
    setAuth({ stores: [], selectedStoreId: null });
    const noStoreMembers = renderAt('/ops/members');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
    noStoreMembers.view.unmount();

    setAuth({
      user: { id: 'admin-1', username: 'admin', platform_role: 'PLATFORM_ADMIN' },
      stores: [],
      selectedStoreId: null,
    });
    const adminOverview = renderAt('/ops');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
    adminOverview.view.unmount();

    const adminStores = renderAt('/ops/stores');
    expect(await screen.findByText('无权限访问')).toBeInTheDocument();
    adminStores.view.unmount();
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

  it('renders a permitted real ops page and 404 for unknown route', async () => {
    setAuth({
      stores: [{ storeId: 'store-1', name: 'A', role: 'OPS' }],
      selectedStoreId: 'store-1',
    });
    const listSpy = vi.spyOn(opsProductsApi, 'list').mockResolvedValue({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderAt('/ops/products');
    expect(await screen.findByRole('heading', { name: '商品管理' })).toBeInTheDocument();
    expect(await screen.findByText('暂无商品')).toBeInTheDocument();
    expect(screen.getByTestId('create-product-draft')).toBeInTheDocument();
    expect(screen.queryByText('占位 · 待接后端')).not.toBeInTheDocument();
    expect(listSpy).toHaveBeenCalledWith(
      expect.objectContaining({ page: 1, page_size: 20, sort: '-created_at' }),
      expect.anything(),
    );
    first.view.unmount();
    listSpy.mockRestore();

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

    const noStoreMenu = buildOpsMenuItems(
      accessContextFromAuth({
        status: 'authenticated',
        user: { platform_role: 'NONE' },
        stores: [],
        selectedStoreId: null,
      }),
    );
    const noStoreKeys = noStoreMenu.flatMap((group) => group.children?.map((item) => item.key) ?? []);
    expect(noStoreKeys).toContain('/ops');
    expect(noStoreKeys).toContain('/ops/stores');
    expect(noStoreKeys).not.toContain('/ops/members');
    expect(noStoreKeys).not.toContain('/ops/products');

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
    expect(csKeys).toContain('/ops/audit-logs');
    expect(csKeys).not.toContain('/ops/eval');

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
