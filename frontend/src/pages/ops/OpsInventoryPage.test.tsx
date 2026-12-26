import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Inventory, InventoryPolicy } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsInventoryPage } from './OpsInventoryPage';

vi.mock('@/api/opsInventory', () => ({
  opsInventoryApi: {
    listInventory: vi.fn(),
    getInventory: vi.fn(),
    listPolicies: vi.fn(),
    updatePolicy: vi.fn(),
    listAlerts: vi.fn(),
    ackAlert: vi.fn(),
    closeAlert: vi.fn(),
    listPurchaseOrders: vi.fn(),
    receivePurchaseOrder: vi.fn(),
  },
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: {
    createProposal: vi.fn(),
  },
}));

import { opsInventoryApi } from '@/api/opsInventory';
import { opsActionsApi } from '@/api/opsActions';

const inventoryMock = vi.mocked(opsInventoryApi);
const actionsMock = vi.mocked(opsActionsApi);

const inventoryItem: Inventory = {
  id: 'inv-1',
  store_id: 'store-1',
  sku_id: 'sku-1',
  sku_code: 'SKU-1',
  product_id: 'product-1',
  product_title: '星曜手机',
  spec_json: { 颜色: '蓝' },
  on_hand: 20,
  reserved: 3,
  locked: 2,
  available: 15,
  version: 4,
  paid_qty_7d: 12,
  net_sales_qty_7d: 10,
  avg_daily_net_sales_7d: 1.43,
  sellable_days: 10,
  suggested_qty: 30,
  on_order_qty: 0,
  target_stock: 40,
  alert_types: ['LOW_STOCK'],
  updated_at: '2026-12-26T10:00:00',
};

const basePolicy: InventoryPolicy = {
  id: 'policy-1',
  store_id: 'store-1',
  sku_id: 'sku-1',
  safety_stock: 10,
  lead_time_days: 7,
  safety_cover_days: 3,
  near_stockout_days: 3,
  slow_moving_days: 30,
  slow_moving_min_available: 20,
  version: 2,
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

function renderPage(entry = '/ops/inventory') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/inventory"
          element={
            <>
              <OpsInventoryPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsInventoryPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    inventoryMock.listInventory.mockResolvedValue({
      items: [inventoryItem],
      total: 1,
      page: 1,
      page_size: 20,
    });
    inventoryMock.getInventory.mockResolvedValue(inventoryItem);
    inventoryMock.listPolicies.mockResolvedValue({
      items: [basePolicy],
      total: 1,
      page: 1,
      page_size: 20,
    });
    inventoryMock.updatePolicy.mockResolvedValue({ ...basePolicy, safety_stock: 25, version: 3 });
    actionsMock.createProposal
      .mockResolvedValueOnce({
        approval_id: 'approval-adjust',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      })
      .mockResolvedValueOnce({
        approval_id: 'approval-purchase',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders inventory cards, restores URL filters and updates URL/query', async () => {
    renderPage('/ops/inventory?status=LOW_STOCK&sku_id=sku-1&page=2&sort=created_at');
    expect(await screen.findByTestId('inventory-card-sku-1')).toBeInTheDocument();
    expect(inventoryMock.listInventory).toHaveBeenCalledWith(
      {
        status: 'LOW_STOCK',
        sku_id: 'sku-1',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=LOW_STOCK&sku_id=sku-1&page=2&sort=created_at',
    );
    const card = screen.getByTestId('inventory-card-sku-1');
    expect(card).toHaveTextContent('星曜手机');
    expect(card).toHaveTextContent('现有库存：20');
    expect(card).toHaveTextContent('预占：3');
    expect(card).toHaveTextContent('锁定：2');
    expect(card).toHaveTextContent('可用：15');
    expect(card).toHaveTextContent('近7天销量：12');
    expect(card).toHaveTextContent('可售天数：10');
    expect(card).toHaveTextContent('建议补货：30');
    expect(card).toHaveTextContent('低库存');
    expect(screen.getByTestId('go-inventory-alerts').closest('a')).toHaveAttribute(
      'href',
      '/ops/inventory/alerts',
    );

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '筛选预警类型' }));
    fireEvent.click(await screen.findByText('滞销'));
    await waitFor(() => expect(inventoryMock.listInventory).toHaveBeenCalledTimes(2));
    expect(inventoryMock.listInventory.mock.calls[1][0]).toMatchObject({
      status: 'SLOW_MOVING',
      sku_id: 'sku-1',
      page: 1,
    });
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        'status=SLOW_MOVING&sku_id=sku-1&sort=created_at',
      ),
    );
  });

  it('shows read-only drawer for CS and blocks platform admin', async () => {
    setActor('CS');
    const first = renderPage();
    await screen.findByTestId('inventory-card-sku-1');
    expect(screen.getByText('只读')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('open-inventory-detail-sku-1'));
    expect(await screen.findByTestId('inventory-detail-drawer')).toBeInTheDocument();
    expect(await screen.findByTestId('inventory-detail-info')).toHaveTextContent(
      '现有库存 on_hand：20',
    );
    expect(await screen.findByTestId('inventory-policy-card')).toHaveTextContent(
      '安全库存：10',
    );
    expect(screen.getByTestId('inventory-detail-available')).toHaveTextContent(
      '可用 available：15',
    );
    expect(screen.queryByTestId('edit-inventory-policy')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-inventory-adjust')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-purchase-proposal')).not.toBeInTheDocument();
    expect(screen.getAllByText('只读').length).toBeGreaterThan(0);
    first.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    inventoryMock.listInventory.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入库存管理')).toBeInTheDocument();
    expect(inventoryMock.listInventory).not.toHaveBeenCalled();
  });

  it('validates and saves policy with expected_version, idempotency retry and refresh', async () => {
    inventoryMock.listPolicies
      .mockResolvedValueOnce({
        items: [basePolicy],
        total: 1,
        page: 1,
        page_size: 20,
      })
      .mockResolvedValueOnce({
        items: [{ ...basePolicy, safety_stock: 25, version: 3 }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    inventoryMock.updatePolicy
      .mockRejectedValueOnce(new ApiError({ code: 'VERSION_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...basePolicy, safety_stock: 25, version: 3 });
    renderPage();
    await screen.findByTestId('inventory-card-sku-1');
    fireEvent.click(screen.getByTestId('open-inventory-detail-sku-1'));
    await screen.findByTestId('inventory-policy-card');
    expect(await screen.findByTestId('inventory-policy-card')).toHaveTextContent('version=2');
    fireEvent.click(await screen.findByTestId('edit-inventory-policy'));
    expect(await screen.findByTestId('inventory-policy-modal')).toBeInTheDocument();
    expect(screen.getByTestId('policy-safety-stock')).toHaveValue('10');

    fireEvent.change(screen.getByTestId('policy-lead-time-days'), { target: { value: '-1' } });
    fireEvent.click(screen.getByTestId('inventory-policy-submit'));
    expect(await screen.findByTestId('inventory-policy-validation-error')).toHaveTextContent(
      '提前期（天）必须是非负整数',
    );
    expect(inventoryMock.updatePolicy).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('policy-lead-time-days'), { target: { value: '7' } });
    fireEvent.change(screen.getByTestId('policy-safety-stock'), { target: { value: '25' } });
    fireEvent.click(screen.getByTestId('inventory-policy-submit'));
    fireEvent.click(screen.getByTestId('inventory-policy-submit'));
    await waitFor(() => expect(inventoryMock.updatePolicy).toHaveBeenCalledTimes(1));
    const [skuId, body, key] = inventoryMock.updatePolicy.mock.calls[0];
    expect(skuId).toBe('sku-1');
    expect(body).toEqual({
      safety_stock: 25,
      lead_time_days: 7,
      safety_cover_days: 3,
      near_stockout_days: 3,
      slow_moving_days: 30,
      slow_moving_min_available: 20,
      expected_version: 2,
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('inventory-policy-error')).toHaveTextContent(
      '乐观锁版本不匹配',
    );
    expect(inventoryMock.getInventory).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('inventory-policy-submit'));
    await waitFor(() => expect(inventoryMock.updatePolicy).toHaveBeenCalledTimes(2));
    expect(inventoryMock.updatePolicy.mock.calls[1][2]).toBe(key!);
    await waitFor(() => expect(inventoryMock.getInventory).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(inventoryMock.listPolicies).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('inventory-detail-notice')).toHaveTextContent(
      '库存策略已保存',
    );
    expect(screen.queryByTestId('inventory-policy-modal')).not.toBeInTheDocument();
    expect(await screen.findByTestId('inventory-policy-card')).toHaveTextContent('安全库存：25');
    expect(screen.getByTestId('inventory-policy-card')).toHaveTextContent('version=3');
  });

  it('submits inventory adjust and purchase proposals through actions API with refresh', async () => {
    renderPage();
    await screen.findByTestId('inventory-card-sku-1');
    fireEvent.click(screen.getByTestId('open-inventory-detail-sku-1'));
    expect(await screen.findByTestId('inventory-detail-info')).toBeInTheDocument();

    // adjust proposal
    fireEvent.click(await screen.findByTestId('open-inventory-adjust'));
    expect(await screen.findByTestId('inventory-adjust-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('inventory-adjust-submit'));
    expect(await screen.findByTestId('inventory-adjust-validation-error')).toHaveTextContent(
      '必须是整数',
    );
    fireEvent.change(screen.getByTestId('inventory-adjust-delta'), { target: { value: '0' } });
    fireEvent.click(screen.getByTestId('inventory-adjust-submit'));
    expect(await screen.findByTestId('inventory-adjust-validation-error')).toHaveTextContent(
      '不能为 0',
    );
    fireEvent.change(screen.getByTestId('inventory-adjust-delta'), { target: { value: ' -5 ' } });
    fireEvent.click(screen.getByTestId('inventory-adjust-submit'));
    expect(await screen.findByTestId('inventory-adjust-validation-error')).toHaveTextContent(
      '请填写库存调整原因',
    );
    fireEvent.change(screen.getByTestId('inventory-adjust-reason'), {
      target: { value: '  盘点盘亏  ' },
    });
    fireEvent.click(screen.getByTestId('inventory-adjust-submit'));
    fireEvent.click(screen.getByTestId('inventory-adjust-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [adjustBody, adjustKey] = actionsMock.createProposal.mock.calls[0];
    expect(adjustBody).toMatchObject({
      action_type: 'ADJUST_INVENTORY',
      approval_mode: 'APPROVAL',
      params: { sku_id: 'sku-1', delta: -5, reason: '盘点盘亏' },
    });
    expect(adjustKey[14]).toBe('7');
    await waitFor(() => expect(inventoryMock.getInventory).toHaveBeenCalledTimes(2));
    const adjustNotice = await screen.findByTestId('inventory-proposal-notice');
    expect(adjustNotice).toHaveTextContent('库存调整提案');
    expect(screen.getByTestId('inventory-proposal-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-adjust',
    );
    expect(screen.queryByTestId('inventory-adjust-modal')).not.toBeInTheDocument();

    // purchase proposal
    fireEvent.click(await screen.findByTestId('open-purchase-proposal'));
    expect(await screen.findByTestId('purchase-proposal-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('purchase-proposal-submit'));
    expect(await screen.findByTestId('purchase-proposal-validation-error')).toHaveTextContent(
      '正整数',
    );
    fireEvent.change(screen.getByTestId('purchase-proposal-quantity'), {
      target: { value: '50' },
    });
    fireEvent.click(screen.getByTestId('purchase-proposal-submit'));
    expect(await screen.findByTestId('purchase-proposal-validation-error')).toHaveTextContent(
      '请填写供应商',
    );
    fireEvent.change(screen.getByTestId('purchase-proposal-supplier'), {
      target: { value: '  供应商甲  ' },
    });
    fireEvent.change(screen.getByTestId('purchase-proposal-expected-at'), {
      target: { value: 'not-a-date' },
    });
    fireEvent.click(screen.getByTestId('purchase-proposal-submit'));
    expect(await screen.findByTestId('purchase-proposal-validation-error')).toHaveTextContent(
      'ISO 8601',
    );
    fireEvent.change(screen.getByTestId('purchase-proposal-expected-at'), {
      target: { value: '2027-01-15T10:00:00Z' },
    });
    fireEvent.click(screen.getByTestId('purchase-proposal-submit'));
    fireEvent.click(screen.getByTestId('purchase-proposal-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(2));
    const [purchaseBody, purchaseKey] = actionsMock.createProposal.mock.calls[1];
    expect(purchaseBody).toMatchObject({
      action_type: 'CREATE_PURCHASE_ORDER',
      approval_mode: 'APPROVAL',
      params: {
        sku_id: 'sku-1',
        quantity: 50,
        supplier: '供应商甲',
        expected_at: '2027-01-15T10:00:00Z',
      },
    });
    expect(purchaseKey[14]).toBe('7');
    await waitFor(() => expect(inventoryMock.getInventory).toHaveBeenCalledTimes(3));
    const purchaseNotice = await screen.findByTestId('inventory-proposal-notice');
    expect(purchaseNotice).toHaveTextContent('采购提案');
    expect(screen.getByTestId('inventory-proposal-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-purchase',
    );
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    inventoryMock.listInventory.mockResolvedValueOnce({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderPage();
    expect(await screen.findByText('暂无库存记录')).toBeInTheDocument();
    first.unmount();

    inventoryMock.listInventory.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看库存列表')).toBeInTheDocument();
    cleanup();

    inventoryMock.listInventory
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [inventoryItem], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('库存列表加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('inventory-card-sku-1')).toBeInTheDocument();
  });
});
