import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { FlashSaleActivityDetail } from '@/api/marketing';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsFlashSalesPage } from './OpsFlashSalesPage';
import { OpsFlashSaleDetailPage } from './OpsFlashSaleDetailPage';

vi.mock('@/api/marketing', () => ({
  opsMarketingApi: {
    listFlashSales: vi.fn(),
    createFlashSale: vi.fn(),
    getFlashSale: vi.fn(),
    updateFlashSale: vi.fn(),
    pauseFlashSale: vi.fn(),
    resumeFlashSale: vi.fn(),
    endFlashSale: vi.fn(),
    listCoupons: vi.fn(),
    createCoupon: vi.fn(),
    getCoupon: vi.fn(),
    updateCoupon: vi.fn(),
    pauseCoupon: vi.fn(),
    resumeCoupon: vi.fn(),
    endCoupon: vi.fn(),
  },
  mallMarketingApi: {},
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: { createProposal: vi.fn() },
}));

vi.mock('@/api/opsInventory', () => ({
  opsInventoryApi: {
    listInventory: vi.fn(),
    getInventory: vi.fn(),
    listAlerts: vi.fn(),
    ackAlert: vi.fn(),
    closeAlert: vi.fn(),
    listPolicies: vi.fn(),
    updatePolicy: vi.fn(),
    listPurchaseOrders: vi.fn(),
    receivePurchaseOrder: vi.fn(),
  },
}));

import { opsMarketingApi } from '@/api/marketing';
import { opsActionsApi } from '@/api/opsActions';
import { opsInventoryApi } from '@/api/opsInventory';

const marketingMock = vi.mocked(opsMarketingApi);
const actionsMock = vi.mocked(opsActionsApi);
const inventoryMock = vi.mocked(opsInventoryApi);

const baseItem = {
  id: 'item-1',
  activity_id: 'fs-1',
  sku_id: 'sku-1',
  sku_code: 'SKU-1',
  product_title: '星耀手机',
  sale_price_cents: 1999,
  activity_stock: 10,
  remaining_stock: 5,
  per_user_limit: 2,
  allow_coupon: true,
  version: 1,
};

const flashScheduled: FlashSaleActivityDetail = {
  id: 'fs-1',
  store_id: 'store-1',
  name: '周末秒杀',
  status: 'SCHEDULED',
  start_at: '2027-01-01T00:00:00Z',
  end_at: '2027-01-01T02:00:00Z',
  approval_id: 'approval-fs',
  version: 3,
  items: [baseItem],
  records: [
    {
      id: 'record-1',
      activity_id: 'fs-1',
      activity_item_id: 'item-1',
      quantity: 1,
      status: 'PAID',
      order_id: 'order-1',
    },
  ],
  records_summary: { total: 3, paid: 1 },
  stats: { gmv_cents: 1999 },
};

const flashDraft: FlashSaleActivityDetail = {
  ...flashScheduled,
  status: 'DRAFT',
  approval_id: null,
  version: 2,
};

const flashRejected: FlashSaleActivityDetail = {
  ...flashScheduled,
  status: 'REJECTED',
  approval_id: null,
  version: 2,
};

const flashActive: FlashSaleActivityDetail = {
  ...flashScheduled,
  status: 'ACTIVE',
  approval_id: null,
  version: 4,
};

const flashPaused: FlashSaleActivityDetail = {
  ...flashScheduled,
  status: 'PAUSED',
  approval_id: null,
  version: 4,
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

function renderAt(entry: string) {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/flash-sales"
          element={
            <>
              <OpsFlashSalesPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/ops/flash-sales/:id" element={<OpsFlashSaleDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ops flash-sale pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    marketingMock.listFlashSales.mockResolvedValue({
      items: [flashScheduled],
      total: 1,
      page: 1,
      page_size: 20,
    });
    marketingMock.createFlashSale.mockResolvedValue(flashDraft);
    marketingMock.getFlashSale.mockResolvedValue(flashScheduled);
    marketingMock.updateFlashSale.mockResolvedValue(flashDraft);
    marketingMock.pauseFlashSale.mockResolvedValue(flashPaused);
    marketingMock.resumeFlashSale.mockResolvedValue(flashActive);
    marketingMock.endFlashSale.mockResolvedValue({ ...flashScheduled, status: 'ENDED' });
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-fs-proposal',
      status: 'PENDING',
      approval_mode: 'APPROVAL',
    });
    inventoryMock.listInventory.mockResolvedValue({
      items: [
        {
          sku_id: 'sku-1',
          sku_code: 'SKU-1',
          product_id: 'product-1',
          product_title: '星耀手机',
          on_hand: 20,
          reserved: 2,
          locked: 2,
          available: 16,
          version: 1,
        },
      ],
      total: 1,
      page: 1,
      page_size: 100,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders flash-sale list with URL filters and role/platform restrictions', async () => {
    renderAt('/ops/flash-sales?status=SCHEDULED&page=2&sort=created_at');
    expect(await screen.findByTestId('ops-flash-sale-card-fs-1')).toBeInTheDocument();
    expect(marketingMock.listFlashSales).toHaveBeenCalledWith(
      { status: 'SCHEDULED', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      '/ops/flash-sales?status=SCHEDULED&page=2&sort=created_at',
    );
    const card = screen.getByTestId('ops-flash-sale-card-fs-1');
    expect(card).toHaveTextContent('已排期');
    expect(card).toHaveTextContent('周末秒杀');
    expect(card).toHaveTextContent('版本：v3');
    expect(card).toHaveTextContent('商品条目：1');
    expect(card).toHaveTextContent('总库存：10 / 剩余：5');
    expect(card).toHaveTextContent('星耀手机');
    expect(screen.getByTestId('ops-flash-sale-approval-link-fs-1')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-fs',
    );
    expect(screen.getByTestId('view-ops-flash-sale-fs-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/flash-sales/fs-1',
    );
    expect(screen.getByTestId('create-flash-sale')).toBeInTheDocument();
    cleanup();

    setActor('CS');
    renderAt('/ops/flash-sales');
    await screen.findByTestId('ops-flash-sale-card-fs-1');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('create-flash-sale')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    marketingMock.listFlashSales.mockClear();
    renderAt('/ops/flash-sales');
    expect(await screen.findByText('平台管理员不进入秒杀管理')).toBeInTheDocument();
    expect(marketingMock.listFlashSales).not.toHaveBeenCalled();
  });

  it('validates and creates a flash-sale draft with SKU items, key retry and refresh', async () => {
    marketingMock.listFlashSales.mockResolvedValue({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    marketingMock.createFlashSale
      .mockRejectedValueOnce(new ApiError({ code: 'VALIDATION_ERROR', httpStatus: 400 }))
      .mockResolvedValueOnce(flashDraft);
    renderAt('/ops/flash-sales');
    await screen.findByText('暂无秒杀活动');
    fireEvent.click(screen.getByTestId('create-flash-sale'));
    expect(await screen.findByTestId('flash-sale-form-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('flash-sale-form-submit'));
    expect(await screen.findByTestId('flash-sale-form-validation-error')).toHaveTextContent(
      '请输入活动名称',
    );
    fireEvent.change(screen.getByTestId('flash-sale-name'), { target: { value: '  新秒杀  ' } });
    fireEvent.change(screen.getByTestId('flash-sale-start-at'), {
      target: { value: '2027-01-01T00:00:00Z' },
    });
    fireEvent.change(screen.getByTestId('flash-sale-end-at'), {
      target: { value: '2027-01-01T02:00:00Z' },
    });
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '活动商品 SKU 1' }));
    fireEvent.click(await screen.findByText('星耀手机（SKU-1）'));
    fireEvent.change(screen.getByTestId('flash-sale-price-0'), { target: { value: '19.99' } });
    fireEvent.change(screen.getByTestId('flash-sale-stock-0'), { target: { value: '10' } });
    fireEvent.change(screen.getByTestId('flash-sale-limit-0'), { target: { value: '2' } });
    fireEvent.click(screen.getByTestId('flash-sale-allow-coupon-0'));
    fireEvent.click(screen.getByTestId('flash-sale-form-submit'));
    fireEvent.click(screen.getByTestId('flash-sale-form-submit'));
    await waitFor(() => expect(marketingMock.createFlashSale).toHaveBeenCalledTimes(1));
    const [body, key] = marketingMock.createFlashSale.mock.calls[0];
    expect(body).toEqual({
      name: '新秒杀',
      start_at: '2027-01-01T00:00:00Z',
      end_at: '2027-01-01T02:00:00Z',
      items: [
        {
          sku_id: 'sku-1',
          sale_price_cents: 1999,
          activity_stock: 10,
          per_user_limit: 2,
          allow_coupon: true,
        },
      ],
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('flash-sale-form-error')).toHaveTextContent('请求参数');
    fireEvent.click(screen.getByTestId('flash-sale-form-submit'));
    await waitFor(() => expect(marketingMock.createFlashSale).toHaveBeenCalledTimes(2));
    expect(marketingMock.createFlashSale.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(marketingMock.listFlashSales).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ops-flash-sales-notice')).toHaveTextContent(
      '秒杀活动草稿已创建',
    );
    expect(screen.queryByTestId('flash-sale-form-modal')).not.toBeInTheDocument();
  });

  it('renders detail items/records/stats and enforces role and status matrix', async () => {
    const first = renderAt('/ops/flash-sales/fs-1');
    expect(await screen.findByTestId('ops-flash-sale-detail')).toBeInTheDocument();
    expect(screen.getByTestId('ops-flash-sale-detail-status')).toHaveTextContent('已排期');
    expect(screen.getByTestId('flash-sale-items-card')).toHaveTextContent('星耀手机');
    expect(screen.getByTestId('flash-sale-items-card')).toHaveTextContent('¥19.99');
    expect(screen.getByTestId('flash-sale-items-card')).toHaveTextContent('10');
    expect(screen.getByTestId('flash-sale-items-card')).toHaveTextContent('5');
    expect(screen.getByTestId('flash-sale-items-card')).toHaveTextContent('允许');
    expect(screen.getByTestId('ops-flash-sale-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-fs',
    );
    expect(screen.getByTestId('flash-sale-records-summary')).toHaveTextContent(
      '总库存 10，剩余 5',
    );
    expect(screen.getByTestId('flash-sale-stats-json')).toHaveTextContent('gmv_cents');
    expect(screen.getByTestId('flash-sale-record-record-1')).toHaveTextContent('已支付');
    expect(screen.getByTestId('flash-sale-record-record-1')).toHaveTextContent('order-1');
    expect(screen.queryByTestId('flash-sale-edit')).not.toBeInTheDocument();
    expect(screen.queryByTestId('flash-sale-publish')).not.toBeInTheDocument();
    expect(screen.getByTestId('flash-sale-increase-stock')).toBeInTheDocument();
    expect(screen.queryByTestId('flash-sale-pause')).not.toBeInTheDocument();
    expect(screen.getByTestId('flash-sale-end')).toBeInTheDocument();
    first.unmount();

    marketingMock.getFlashSale.mockResolvedValueOnce(flashDraft);
    const second = renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('ops-flash-sale-detail');
    expect(screen.getByTestId('flash-sale-edit')).toBeInTheDocument();
    expect(screen.getByTestId('flash-sale-publish')).toBeInTheDocument();
    second.unmount();

    marketingMock.getFlashSale.mockResolvedValueOnce(flashRejected);
    const third = renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('ops-flash-sale-detail');
    expect(screen.getByTestId('flash-sale-edit')).toBeInTheDocument();
    expect(screen.getByTestId('flash-sale-rejected-hint')).toHaveTextContent('回到 DRAFT');
    expect(screen.queryByTestId('flash-sale-publish')).not.toBeInTheDocument();
    third.unmount();

    setActor('CS');
    marketingMock.getFlashSale.mockResolvedValueOnce(flashDraft);
    const fourth = renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('ops-flash-sale-detail');
    expect(screen.queryByTestId('flash-sale-edit')).not.toBeInTheDocument();
    expect(screen.queryByTestId('flash-sale-publish')).not.toBeInTheDocument();
    expect(screen.queryByTestId('flash-sale-end')).not.toBeInTheDocument();
    fourth.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    marketingMock.getFlashSale.mockClear();
    renderAt('/ops/flash-sales/fs-1');
    expect(await screen.findByText('平台管理员不进入秒杀管理')).toBeInTheDocument();
    expect(marketingMock.getFlashSale).not.toHaveBeenCalled();
  });

  it('edits REJECTED activity with expected_version and publishes via approvals action', async () => {
    marketingMock.getFlashSale
      .mockResolvedValueOnce(flashRejected)
      .mockResolvedValueOnce(flashDraft);
    actionsMock.createProposal
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        approval_id: 'approval-fs-pub',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      });
    renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('flash-sale-edit');
    fireEvent.click(screen.getByTestId('flash-sale-edit'));
    expect(await screen.findByTestId('flash-sale-form-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('flash-sale-name'), { target: { value: '修改后秒杀' } });
    fireEvent.click(screen.getByTestId('flash-sale-form-submit'));
    await waitFor(() => expect(marketingMock.updateFlashSale).toHaveBeenCalledTimes(1));
    const [updateId, updateBody, updateKey] = marketingMock.updateFlashSale.mock.calls[0];
    expect(updateId).toBe('fs-1');
    expect(updateBody).toEqual({
      name: '修改后秒杀',
      start_at: flashRejected.start_at,
      end_at: flashRejected.end_at,
      items: [
        {
          sku_id: 'sku-1',
          sale_price_cents: 1999,
          activity_stock: 10,
          per_user_limit: 2,
          allow_coupon: true,
        },
      ],
      expected_version: 2,
    });
    expect(updateKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('flash-sale-detail-notice')).toHaveTextContent(
      '已保存并回到 DRAFT',
    );
    expect(screen.queryByTestId('flash-sale-form-modal')).not.toBeInTheDocument();

    // publish proposal with same-key retry
    fireEvent.click(screen.getByTestId('flash-sale-publish'));
    fireEvent.click(screen.getByTestId('flash-sale-publish'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [proposalBody, proposalKey] = actionsMock.createProposal.mock.calls[0];
    expect(proposalBody).toMatchObject({
      action_type: 'PUBLISH_FLASH_SALE',
      approval_mode: 'APPROVAL',
      params: { activity_id: 'fs-1' },
    });
    expect(proposalKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('flash-sale-publish-error')).toHaveTextContent(
      '当前业务状态',
    );
    fireEvent.click(screen.getByTestId('flash-sale-publish'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(2));
    expect(actionsMock.createProposal.mock.calls[1][1]).toBe(proposalKey);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(3));
    const notice = await screen.findByTestId('flash-sale-detail-notice');
    expect(notice).toHaveTextContent('已提交发布审批提案');
    expect(screen.getByTestId('flash-sale-proposal-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-fs-pub',
    );
  });

  it('submits increase-stock proposal and runs direct pause/resume/end endpoints with keys', async () => {
    // increase stock + end on SCHEDULED
    marketingMock.endFlashSale.mockResolvedValue({ ...flashScheduled, status: 'ENDED' });
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-stock',
      status: 'PENDING',
      approval_mode: 'APPROVAL',
    });
    const first = renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('flash-sale-increase-stock');
    fireEvent.click(screen.getByTestId('flash-sale-increase-stock'));
    expect(await screen.findByTestId('flash-increase-stock-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('flash-increase-submit'));
    expect(await screen.findByTestId('flash-increase-validation-error')).toHaveTextContent(
      '请至少填写',
    );
    fireEvent.change(screen.getByTestId('flash-increase-input-item-1'), {
      target: { value: '0' },
    });
    fireEvent.click(screen.getByTestId('flash-increase-submit'));
    expect(await screen.findByTestId('flash-increase-validation-error')).toHaveTextContent(
      '正整数',
    );
    fireEvent.change(screen.getByTestId('flash-increase-input-item-1'), {
      target: { value: '5' },
    });
    fireEvent.click(screen.getByTestId('flash-increase-submit'));
    fireEvent.click(screen.getByTestId('flash-increase-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [stockBody, stockKey] = actionsMock.createProposal.mock.calls[0];
    expect(stockBody).toMatchObject({
      action_type: 'INCREASE_FLASH_SALE_STOCK',
      approval_mode: 'APPROVAL',
      params: {
        activity_id: 'fs-1',
        items: [{ activity_item_id: 'item-1', delta: 5 }],
      },
    });
    expect(stockKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('flash-sale-detail-notice')).toHaveTextContent(
      '已提交加库存审批提案',
    );
    expect(screen.getByTestId('flash-sale-proposal-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-stock',
    );

    fireEvent.click(await screen.findByTestId('flash-sale-end'));
    await waitFor(() => expect(marketingMock.endFlashSale).toHaveBeenCalledTimes(1));
    expect(marketingMock.endFlashSale.mock.calls[0][0]).toBe('fs-1');
    expect(marketingMock.endFlashSale.mock.calls[0][1]).toMatch(/^[0-9a-f-]{36}$/);
    first.unmount();

    // pause retry on ACTIVE
    marketingMock.getFlashSale.mockClear();
    marketingMock.pauseFlashSale
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(flashPaused);
    marketingMock.getFlashSale
      .mockResolvedValueOnce(flashActive)
      .mockResolvedValueOnce(flashActive);
    const second = renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('flash-sale-pause');
    fireEvent.click(screen.getByTestId('flash-sale-pause'));
    fireEvent.click(screen.getByTestId('flash-sale-pause'));
    await waitFor(() => expect(marketingMock.pauseFlashSale).toHaveBeenCalledTimes(1));
    const [pauseId, pauseKey] = marketingMock.pauseFlashSale.mock.calls[0];
    expect(pauseId).toBe('fs-1');
    expect(pauseKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('flash-sale-pause-error')).toHaveTextContent('当前业务状态');
    fireEvent.click(screen.getByTestId('flash-sale-pause'));
    await waitFor(() => expect(marketingMock.pauseFlashSale).toHaveBeenCalledTimes(2));
    expect(marketingMock.pauseFlashSale.mock.calls[1][1]).toBe(pauseKey);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('flash-sale-detail-notice')).toHaveTextContent(
      '已暂停秒杀活动',
    );
    second.unmount();

    // resume on PAUSED
    marketingMock.getFlashSale.mockClear();
    marketingMock.getFlashSale.mockResolvedValueOnce(flashPaused);
    renderAt('/ops/flash-sales/fs-1');
    await screen.findByTestId('flash-sale-resume');
    fireEvent.click(screen.getByTestId('flash-sale-resume'));
    await waitFor(() => expect(marketingMock.resumeFlashSale).toHaveBeenCalledTimes(1));
    expect(marketingMock.resumeFlashSale.mock.calls[0][0]).toBe('fs-1');
    expect(marketingMock.resumeFlashSale.mock.calls[0][1]).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getFlashSale).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('flash-sale-detail-notice')).toHaveTextContent(
      '已恢复秒杀活动',
    );
  });
});
