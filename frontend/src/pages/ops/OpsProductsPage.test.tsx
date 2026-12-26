import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Product } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsProductsPage } from './OpsProductsPage';

vi.mock('@/api/opsProducts', () => ({
  opsProductsApi: {
    list: vi.fn(),
    get: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    checkCompliance: vi.fn(),
    listVersions: vi.fn(),
  },
}));

import { opsProductsApi } from '@/api/opsProducts';

const opsMock = vi.mocked(opsProductsApi);

const CATEGORY_ID = '11111111-1111-7111-8111-111111111111';

const productDraft: Product = {
  id: 'product-1',
  store_id: 'store-1',
  spu_code: 'SPU-1',
  category_id: CATEGORY_ID,
  title: '草稿手机',
  brand: '星曜',
  description: '草稿描述',
  status: 'DRAFT',
  current_version_no: 1,
  compliance_status: null,
  risk_level: 'LOW',
  version: 2,
  min_price_cents: 1999,
  created_at: '2026-12-26T10:00:00',
  skus: [
    {
      id: 'sku-1',
      product_id: 'product-1',
      sku_code: 'SKU-1',
      spec_json: { 颜色: '蓝' },
      price_cents: 1999,
      cost_cents: 1000,
      status: 'ACTIVE',
    },
  ],
};

const productOnline: Product = {
  ...productDraft,
  id: 'product-online',
  spu_code: 'SPU-ONLINE',
  title: '在售手机',
  status: 'ONLINE',
  current_version_no: 3,
  compliance_status: 'PASS',
  version: 4,
  min_price_cents: 2999,
};

function setActor(role: StoreRole | null, platformRole = 'NONE') {
  useAuthStore.setState({
    status: 'authenticated',
    user: { id: 'u-1', username: 'operator', platform_role: platformRole },
    stores: role ? [{ storeId: 'store-1', name: '演示店铺', role }] : [],
    selectedStoreId: role ? 'store-1' : null,
    storeEpoch: 0,
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

function renderPage(entry = '/ops/products') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/products"
          element={
            <>
              <OpsProductsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsProductsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    opsMock.list.mockResolvedValue({
      items: [productDraft, productOnline],
      total: 2,
      page: 1,
      page_size: 20,
    });
    opsMock.get.mockResolvedValue({
      ...productDraft,
      compliance: null,
      current_approval: null,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders product cards, restores URL filters and updates URL/query', async () => {
    renderPage(
      '/ops/products?status=DRAFT&category_id=11111111-1111-7111-8111-111111111111&keyword=手机&page=2&sort=created_at',
    );
    expect(await screen.findByTestId('ops-product-card-product-1')).toBeInTheDocument();
    expect(opsMock.list).toHaveBeenCalledWith(
      {
        status: 'DRAFT',
        category_id: CATEGORY_ID,
        keyword: '手机',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      `status=DRAFT&category_id=${CATEGORY_ID}&keyword=手机&page=2&sort=created_at`,
    );
    const draftCard = screen.getByTestId('ops-product-card-product-1');
    expect(draftCard).toHaveTextContent('草稿');
    expect(draftCard).toHaveTextContent('合规：未检查');
    expect(draftCard).toHaveTextContent('版本：v1');
    expect(draftCard).toHaveTextContent('最低价：¥19.99');
    expect(draftCard).toHaveTextContent('风险：低');
    expect(screen.getByTestId('view-ops-product-product-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/products/product-1',
    );
    expect(screen.getByTestId('edit-product-product-1')).toBeInTheDocument();
    expect(screen.queryByTestId('edit-product-product-online')).not.toBeInTheDocument();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '筛选商品状态' }));
    fireEvent.click(await screen.findByText('已拒绝'));
    await waitFor(() => expect(opsMock.list).toHaveBeenCalledTimes(2));
    expect(opsMock.list.mock.calls[1][0]).toMatchObject({
      status: 'REJECTED',
      category_id: CATEGORY_ID,
      keyword: '手机',
      page: 1,
    });
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        `status=REJECTED&category_id=${CATEGORY_ID}&keyword=%E6%89%8B%E6%9C%BA&sort=created_at`,
      ),
    );
  });

  it('enforces read-only CS/APPROVER and blocks platform admin', async () => {
    setActor('CS');
    renderPage();
    await screen.findByTestId('ops-product-card-product-1');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('create-product-draft')).not.toBeInTheDocument();
    expect(screen.queryByTestId('edit-product-product-1')).not.toBeInTheDocument();
    cleanup();

    setActor('APPROVER');
    renderPage();
    await screen.findByTestId('ops-product-card-product-1');
    expect(screen.queryByTestId('create-product-draft')).not.toBeInTheDocument();
    expect(screen.queryByTestId('edit-product-product-1')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    opsMock.list.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入商品管理')).toBeInTheDocument();
    expect(opsMock.list).not.toHaveBeenCalled();
  });

  it('validates and creates a draft with idempotency key retry and refreshes list', async () => {
    opsMock.create
      .mockRejectedValueOnce(new ApiError({ code: 'VALIDATION_ERROR', httpStatus: 400 }))
      .mockResolvedValueOnce({ ...productDraft, id: 'product-created', title: '新商品' });
    renderPage();
    await screen.findByTestId('ops-product-card-product-1');
    fireEvent.click(screen.getByTestId('create-product-draft'));
    expect(await screen.findByTestId('product-form-modal')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('product-form-submit'));
    expect(await screen.findByTestId('product-form-validation-error')).toHaveTextContent(
      '请输入商品标题',
    );
    expect(opsMock.create).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('product-spu-code'), { target: { value: '  SPU-NEW  ' } });
    fireEvent.change(screen.getByTestId('product-category-id'), {
      target: { value: CATEGORY_ID },
    });
    fireEvent.change(screen.getByTestId('product-title'), { target: { value: '  新商品  ' } });
    fireEvent.change(screen.getByTestId('product-brand'), { target: { value: '星耀' } });
    fireEvent.change(screen.getByTestId('product-description'), { target: { value: '描述' } });
    fireEvent.change(screen.getByTestId('product-selling-points'), {
      target: { value: '卖点一\n卖点二' },
    });
    fireEvent.change(screen.getByTestId('product-images'), {
      target: { value: '/seed/placeholders/digital_phone.svg' },
    });
    fireEvent.change(screen.getByTestId('product-sku-code-0'), { target: { value: 'SKU-NEW' } });
    fireEvent.change(screen.getByTestId('product-sku-price-0'), { target: { value: '19.99' } });
    fireEvent.change(screen.getByTestId('product-sku-cost-0'), { target: { value: '10' } });
    fireEvent.change(screen.getByTestId('product-sku-spec-0'), {
      target: { value: '{"颜色":"蓝"}' },
    });
    fireEvent.click(screen.getByTestId('product-form-submit'));
    fireEvent.click(screen.getByTestId('product-form-submit'));

    await waitFor(() => expect(opsMock.create).toHaveBeenCalledTimes(1));
    const [body, key] = opsMock.create.mock.calls[0];
    expect(body).toEqual({
      spu_code: 'SPU-NEW',
      category_id: CATEGORY_ID,
      title: '新商品',
      brand: '星耀',
      description: '描述',
      selling_points: ['卖点一', '卖点二'],
      images: ['/seed/placeholders/digital_phone.svg'],
      skus: [
        {
          sku_code: 'SKU-NEW',
          spec: { 颜色: '蓝' },
          price_cents: 1999,
          cost_cents: 1000,
          active: true,
        },
      ],
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('product-form-error')).toHaveTextContent('请求参数');

    fireEvent.click(screen.getByTestId('product-form-submit'));
    await waitFor(() => expect(opsMock.create).toHaveBeenCalledTimes(2));
    expect(opsMock.create.mock.calls[1][1]).toBe(key!);
    await waitFor(() => expect(opsMock.list).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ops-products-notice')).toHaveTextContent('商品草稿已创建');
    expect(screen.queryByTestId('product-form-modal')).not.toBeInTheDocument();
  });

  it('loads product detail and saves edits with expected_version', async () => {
    opsMock.update.mockResolvedValue({ ...productDraft, title: '修改后标题', version: 3 });
    renderPage();
    await screen.findByTestId('ops-product-card-product-1');
    fireEvent.click(screen.getByTestId('edit-product-product-1'));
    expect(await screen.findByTestId('product-form-modal')).toBeInTheDocument();
    expect(opsMock.get).toHaveBeenCalledWith('product-1');
    expect(screen.getByTestId('product-title')).toHaveValue('草稿手机');
    expect(screen.getByTestId('product-sku-code-0')).toHaveValue('SKU-1');

    fireEvent.change(screen.getByTestId('product-title'), {
      target: { value: '  修改后标题  ' },
    });
    fireEvent.change(screen.getByTestId('product-sku-price-0'), { target: { value: '29.99' } });
    fireEvent.click(screen.getByTestId('product-form-submit'));
    await waitFor(() => expect(opsMock.update).toHaveBeenCalledTimes(1));
    const [id, body, key] = opsMock.update.mock.calls[0];
    expect(id).toBe('product-1');
    expect(body).toMatchObject({
      title: '修改后标题',
      brand: '星曜',
      description: '草稿描述',
      expected_version: 2,
      skus: [
        {
          sku_id: 'sku-1',
          sku_code: 'SKU-1',
          spec: { 颜色: '蓝' },
          price_cents: 2999,
          cost_cents: 1000,
          active: true,
        },
      ],
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(opsMock.list).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ops-products-notice')).toHaveTextContent('商品草稿已保存');
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    opsMock.list.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 20 });
    const first = renderPage();
    expect(await screen.findByText('暂无商品')).toBeInTheDocument();
    first.unmount();

    opsMock.list.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看商品列表')).toBeInTheDocument();
    cleanup();

    opsMock.list
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [productDraft], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('商品列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-product-card-product-1')).toBeInTheDocument();
  });
});
