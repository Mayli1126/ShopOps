import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type {
  ComplianceResult,
  OpsProductDetail,
  ProductVersion,
} from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsProductDetailPage } from './OpsProductDetailPage';

vi.mock('@/api/opsProducts', () => ({
  opsProductsApi: {
    get: vi.fn(),
    listVersions: vi.fn(),
    checkCompliance: vi.fn(),
    create: vi.fn(),
    update: vi.fn(),
    list: vi.fn(),
  },
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: {
    createProposal: vi.fn(),
  },
}));

import { opsProductsApi } from '@/api/opsProducts';
import { opsActionsApi } from '@/api/opsActions';

const productsMock = vi.mocked(opsProductsApi);
const actionsMock = vi.mocked(opsActionsApi);

const CATEGORY_ID = '11111111-1111-7111-8111-111111111111';

const baseProduct: OpsProductDetail = {
  id: 'product-1',
  store_id: 'store-1',
  spu_code: 'SPU-1',
  category_id: CATEGORY_ID,
  title: '星曜手机',
  brand: '星曜',
  description: '商品描述',
  selling_points_json: ['轻薄', '长续航'],
  images_json: ['/seed/placeholders/digital_phone.svg'],
  status: 'DRAFT',
  current_version_no: 2,
  compliance_status: 'PASS',
  risk_level: 'LOW',
  version: 5,
  min_price_cents: 1999,
  skus: [
    {
      id: 'sku-1',
      product_id: 'product-1',
      sku_code: 'SKU-1',
      spec_json: { 颜色: '蓝' },
      price_cents: 1999,
      cost_cents: 1000,
      status: 'ACTIVE',
      available: 8,
    },
    {
      id: 'sku-2',
      product_id: 'product-1',
      sku_code: 'SKU-2',
      spec_json: { 颜色: '黑' },
      price_cents: 2999,
      cost_cents: 1500,
      status: 'ACTIVE',
      available: 3,
    },
  ],
  compliance: {
    product_id: 'product-1',
    version_no: 2,
    status: 'PASS',
    issues: [],
    checker_version: 'checker-1',
    checked_at: '2026-12-26T10:00:00',
  },
  current_approval: null,
  created_at: '2026-12-26T09:00:00',
  updated_at: '2026-12-26T10:00:00',
};

const failedProduct: OpsProductDetail = {
  ...baseProduct,
  compliance_status: 'FAIL',
  compliance: {
    product_id: 'product-1',
    version_no: 2,
    status: 'FAIL',
    issues: [
      {
        code: 'TITLE_TOO_LONG',
        severity: 'ERROR',
        field: 'title',
        message: '标题长度超过限制',
        suggestion: '请缩短商品标题',
      },
    ],
    checker_version: 'checker-1',
    checked_at: '2026-12-26T10:00:00',
  },
};

const onlineProduct: OpsProductDetail = {
  ...baseProduct,
  status: 'ONLINE',
  current_version_no: 3,
  version: 7,
  compliance_status: 'PASS',
};

const versions: ProductVersion[] = [
  {
    id: 'v1',
    product_id: 'product-1',
    version_no: 1,
    snapshot_json: { title: '旧版标题' },
    compliance_json: { status: 'PASS' },
    source: 'CREATE',
    created_at: '2026-12-26T08:00:00',
  },
  {
    id: 'v3',
    product_id: 'product-1',
    version_no: 3,
    snapshot_json: { title: '当前标题' },
    compliance_json: null,
    source: 'DRAFT_EDIT',
    created_at: '2026-12-26T10:00:00',
  },
  {
    id: 'v2',
    product_id: 'product-1',
    version_no: 2,
    snapshot_json: { title: '中间标题' },
    compliance_json: { status: 'FAIL' },
    source: 'SUBMIT',
    created_at: '2026-12-26T09:00:00',
  },
];

const passedResult: ComplianceResult = {
  product_id: 'product-1',
  version_no: 2,
  status: 'PASS',
  issues: [],
  checker_version: 'checker-1',
  checked_at: '2026-12-26T11:00:00',
};

const approval = {
  id: 'approval-current',
  store_id: 'store-1',
  approval_mode: 'APPROVAL' as const,
  action_type: 'PUBLISH_PRODUCT' as const,
  request_key: 'request-key-1',
  status: 'PENDING' as const,
  summary: '发布商品审批',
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

function renderDetail() {
  return render(
    <MemoryRouter
      initialEntries={['/ops/products/product-1']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/ops/products/:id" element={<OpsProductDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsProductDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    productsMock.get.mockResolvedValue(baseProduct);
    productsMock.listVersions.mockResolvedValue({
      items: versions,
      total: versions.length,
      page: 1,
      page_size: 100,
    });
    productsMock.checkCompliance.mockResolvedValue(passedResult);
    productsMock.update.mockResolvedValue({ ...baseProduct, title: '修改标题', version: 6 });
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-new',
      status: 'PENDING',
      approval_mode: 'APPROVAL',
      summary: '审批提案',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders detail, SKUs, compliance issues, versions desc and current approval link', async () => {
    productsMock.get.mockResolvedValueOnce({
      ...failedProduct,
      current_approval: approval,
    });
    renderDetail();
    expect(await screen.findByTestId('ops-product-detail')).toBeInTheDocument();
    expect(screen.getByTestId('product-detail-status')).toHaveTextContent('草稿');
    expect(screen.getByTestId('product-detail-compliance-status')).toHaveTextContent(
      '合规：合规不通过',
    );
    expect(screen.getByText('星曜手机')).toBeInTheDocument();
    expect(screen.getByText('SPU：SPU-1')).toBeInTheDocument();
    expect(screen.getByText('商品 ID：product-1')).toBeInTheDocument();
    expect(screen.getByText('品牌：星曜')).toBeInTheDocument();
    expect(screen.getByTestId('product-skus-card')).toHaveTextContent('SKU-1');
    expect(screen.getByTestId('product-skus-card')).toHaveTextContent('¥19.99');
    expect(screen.getByTestId('product-skus-card')).toHaveTextContent('¥10.00');

    const complianceCard = screen.getByTestId('product-compliance-card');
    expect(complianceCard).toHaveTextContent('合规不通过');
    expect(complianceCard).toHaveTextContent('v2');
    expect(complianceCard).toHaveTextContent('checker-1');
    expect(screen.getByTestId('compliance-issue-0')).toHaveTextContent('TITLE_TOO_LONG');
    expect(screen.getByTestId('compliance-issue-0')).toHaveTextContent('ERROR');
    expect(screen.getByTestId('compliance-issue-0')).toHaveTextContent('标题长度超过限制');
    expect(screen.getByTestId('compliance-issue-0')).toHaveTextContent('请缩短商品标题');

    const approvalLink = screen.getByTestId('product-current-approval-link');
    expect(approvalLink).toHaveAttribute('href', '/ops/approvals/approval-current');
    expect(screen.getByTestId('product-current-approval')).toHaveTextContent('发布商品审批');

    expect(await screen.findByTestId('product-version-3')).toBeInTheDocument();
    const renderedVersionIds = Array.from(
      document.querySelectorAll('[data-testid^="product-version-"]'),
    )
      .map((node) => node.getAttribute('data-testid') ?? '')
      .filter((testId) => /^product-version-\d+$/.test(testId));
    expect(renderedVersionIds).toEqual([
      'product-version-3',
      'product-version-2',
      'product-version-1',
    ]);
    expect(screen.getByTestId('product-version-snapshot-1')).toHaveTextContent('旧版标题');
    expect(screen.getByTestId('product-version-compliance-1')).toHaveTextContent('PASS');
    expect(screen.getByTestId('product-version-3')).toHaveTextContent('草稿编辑');
    expect(screen.getByTestId('product-version-3')).toHaveTextContent('无合规快照');

    expect(screen.getByTestId('edit-product')).toBeInTheDocument();
    expect(screen.getByTestId('check-product-compliance')).toBeInTheDocument();
    expect(screen.getByTestId('propose-publish')).toBeDisabled();
    expect(screen.getByTestId('publish-block-reason')).toHaveTextContent('合规');
    expect(screen.queryByTestId('propose-price-change')).not.toBeInTheDocument();
    expect(screen.queryByTestId('propose-offline')).not.toBeInTheDocument();
    expect(screen.queryByTestId('propose-rollback')).not.toBeInTheDocument();
  });

  it('runs compliance check, retries same key on failure and refreshes authoritative result', async () => {
    productsMock.get
      .mockResolvedValueOnce(failedProduct)
      .mockResolvedValueOnce(baseProduct);
    productsMock.checkCompliance
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(passedResult);
    renderDetail();
    await screen.findByTestId('check-product-compliance');
    fireEvent.click(screen.getByTestId('check-product-compliance'));
    await waitFor(() => expect(productsMock.checkCompliance).toHaveBeenCalledTimes(1));
    const [productId, key] = productsMock.checkCompliance.mock.calls[0];
    expect(productId).toBe('product-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('product-compliance-error')).toHaveTextContent(
      '当前业务状态',
    );
    expect(productsMock.get).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('check-product-compliance'));
    await waitFor(() => expect(productsMock.checkCompliance).toHaveBeenCalledTimes(2));
    expect(productsMock.checkCompliance.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('product-detail-compliance-status')).toHaveTextContent(
        '合规：合规通过',
      ),
    );
    expect(screen.getByTestId('product-success-notice')).toHaveTextContent('合规检查通过');
    expect(screen.getByTestId('compliance-result-status')).toHaveTextContent('合规通过');
    expect(screen.getByTestId('propose-publish')).toBeEnabled();
  });

  it('submits publish proposal with APPROVAL/key, shows approval link and refreshes', async () => {
    productsMock.get
      .mockResolvedValueOnce(baseProduct)
      .mockResolvedValueOnce({
        ...baseProduct,
        status: 'PENDING_REVIEW',
        current_approval: { ...approval, id: 'approval-new' },
      });
    renderDetail();
    await screen.findByTestId('propose-publish');
    fireEvent.click(screen.getByTestId('propose-publish'));
    expect(await screen.findByTestId('product-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('product-action-submit'));
    fireEvent.click(screen.getByTestId('product-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [body, key] = actionsMock.createProposal.mock.calls[0];
    expect(body).toMatchObject({
      action_type: 'PUBLISH_PRODUCT',
      approval_mode: 'APPROVAL',
      params: { product_id: 'product-1' },
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(2));
    const notice = await screen.findByTestId('product-proposal-notice');
    expect(notice).toHaveTextContent('发布审批提案');
    expect(screen.getByTestId('product-proposal-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-new',
    );
    expect(screen.queryByTestId('product-action-modal')).not.toBeInTheDocument();
    expect(screen.getByTestId('product-detail-status')).toHaveTextContent('待审批');
  });

  it('submits ONLINE price/offline/rollback proposals with action-specific params', async () => {
    productsMock.get.mockResolvedValue(onlineProduct);
    renderDetail();
    await screen.findByTestId('propose-price-change');
    expect(screen.queryByTestId('edit-product')).not.toBeInTheDocument();
    expect(screen.queryByTestId('check-product-compliance')).not.toBeInTheDocument();
    expect(screen.getByTestId('propose-offline')).toBeInTheDocument();
    expect(screen.getByTestId('propose-rollback')).toBeInTheDocument();

    // price change
    fireEvent.click(screen.getByTestId('propose-price-change'));
    expect(await screen.findByTestId('product-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('product-action-submit'));
    expect(await screen.findByTestId('product-action-validation-error')).toHaveTextContent(
      '至少修改一个',
    );
    fireEvent.change(screen.getByTestId('price-input-sku-2'), { target: { value: '35.50' } });
    fireEvent.click(screen.getByTestId('product-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    expect(actionsMock.createProposal.mock.calls[0][0]).toMatchObject({
      action_type: 'UPDATE_PRODUCT_PRICE',
      approval_mode: 'APPROVAL',
      params: { product_id: 'product-1', sku_prices: { 'sku-2': 3550 } },
    });
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(2));
    await screen.findByTestId('propose-offline');

    // offline
    fireEvent.click(screen.getByTestId('propose-offline'));
    expect(await screen.findByTestId('product-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('product-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(2));
    expect(actionsMock.createProposal.mock.calls[1][0]).toMatchObject({
      action_type: 'OFFLINE_PRODUCT',
      approval_mode: 'APPROVAL',
      params: { product_id: 'product-1' },
    });
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(3));
    await screen.findByTestId('propose-rollback');

    // rollback
    fireEvent.click(screen.getByTestId('propose-rollback'));
    expect(await screen.findByTestId('product-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('product-action-submit'));
    expect(await screen.findByTestId('product-action-validation-error')).toHaveTextContent(
      '请选择要回滚的目标版本',
    );
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '回滚目标版本' }));
    fireEvent.click(await screen.findByText('v2 · 提交发布'));
    fireEvent.click(screen.getByTestId('product-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(3));
    expect(actionsMock.createProposal.mock.calls[2][0]).toMatchObject({
      action_type: 'ROLLBACK_PRODUCT_VERSION',
      approval_mode: 'APPROVAL',
      params: { product_id: 'product-1', target_version_no: 2 },
    });
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(4));
  });

  it('saves draft edits from detail with expected_version', async () => {
    renderDetail();
    await screen.findByTestId('edit-product');
    fireEvent.click(screen.getByTestId('edit-product'));
    expect(await screen.findByTestId('product-form-modal')).toBeInTheDocument();
    expect(screen.getByTestId('product-title')).toHaveValue('星曜手机');
    fireEvent.change(screen.getByTestId('product-title'), { target: { value: '修改标题' } });
    fireEvent.click(screen.getByTestId('product-form-submit'));
    await waitFor(() => expect(productsMock.update).toHaveBeenCalledTimes(1));
    const [id, body, key] = productsMock.update.mock.calls[0];
    expect(id).toBe('product-1');
    expect(body).toMatchObject({ title: '修改标题', expected_version: 5 });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(productsMock.get).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('product-success-notice')).toHaveTextContent('草稿已保存');
  });

  it('enforces read-only CS/APPROVER, blocks platform admin and handles errors', async () => {
    setActor('CS');
    productsMock.get.mockResolvedValueOnce({
      ...baseProduct,
      current_approval: approval,
    });
    const first = renderDetail();
    await screen.findByTestId('ops-product-detail');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('edit-product')).not.toBeInTheDocument();
    expect(screen.queryByTestId('check-product-compliance')).not.toBeInTheDocument();
    expect(screen.queryByTestId('propose-publish')).not.toBeInTheDocument();
    expect(screen.getByTestId('product-current-approval-link')).toBeInTheDocument();
    first.unmount();

    setActor('APPROVER');
    productsMock.get.mockResolvedValueOnce(baseProduct);
    const second = renderDetail();
    await screen.findByTestId('ops-product-detail');
    expect(screen.queryByTestId('edit-product')).not.toBeInTheDocument();
    expect(screen.queryByTestId('check-product-compliance')).not.toBeInTheDocument();
    second.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    productsMock.get.mockClear();
    productsMock.listVersions.mockClear();
    const third = renderDetail();
    expect(await screen.findByText('平台管理员不进入商品管理')).toBeInTheDocument();
    expect(productsMock.get).not.toHaveBeenCalled();
    expect(productsMock.listVersions).not.toHaveBeenCalled();
    third.unmount();

    setActor('STORE_ADMIN');
    productsMock.get.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    renderDetail();
    expect(await screen.findByText('商品不存在')).toBeInTheDocument();
    cleanup();

    productsMock.get
      .mockRejectedValueOnce(new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }))
      .mockResolvedValue(baseProduct);
    renderDetail();
    expect(await screen.findByText('无权查看该商品')).toBeInTheDocument();
    cleanup();

    productsMock.get
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue(baseProduct);
    renderDetail();
    expect(await screen.findByText('商品详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-product-detail')).toBeInTheDocument();
  });
});
