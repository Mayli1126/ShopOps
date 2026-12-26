import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { PurchaseOrder } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsPurchaseOrdersPage } from './OpsPurchaseOrdersPage';

vi.mock('@/api/opsInventory', () => ({
  opsInventoryApi: {
    listPurchaseOrders: vi.fn(),
    receivePurchaseOrder: vi.fn(),
    listInventory: vi.fn(),
    getInventory: vi.fn(),
    listAlerts: vi.fn(),
    ackAlert: vi.fn(),
    closeAlert: vi.fn(),
    listPolicies: vi.fn(),
    updatePolicy: vi.fn(),
  },
}));

import { opsInventoryApi } from '@/api/opsInventory';

const inventoryMock = vi.mocked(opsInventoryApi);

const orderedOrder: PurchaseOrder = {
  id: 'po-ordered',
  store_id: 'store-1',
  sku_id: 'sku-1',
  sku_code: 'SKU-1',
  product_title: '星曜手机',
  quantity: 100,
  received_quantity: 0,
  status: 'ORDERED',
  approval_id: 'approval-po-1',
  supplier: '供应商甲',
  expected_at: '2027-01-15T10:00:00Z',
  version: 1,
  created_at: '2026-12-26T10:00:00',
};

const partialOrder: PurchaseOrder = {
  ...orderedOrder,
  id: 'po-partial',
  quantity: 50,
  received_quantity: 20,
  status: 'PARTIALLY_RECEIVED',
  approval_id: null,
  supplier: '供应商乙',
};

const receivedOrder: PurchaseOrder = {
  ...orderedOrder,
  id: 'po-received',
  quantity: 30,
  received_quantity: 30,
  status: 'RECEIVED',
  approval_id: null,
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

function renderPage(entry = '/ops/purchase-orders') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/purchase-orders"
          element={
            <>
              <OpsPurchaseOrdersPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>
  );
}

describe('OpsPurchaseOrdersPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    inventoryMock.listPurchaseOrders.mockResolvedValue({
      items: [orderedOrder, partialOrder, receivedOrder],
      total: 3,
      page: 1,
      page_size: 20,
    });
    inventoryMock.receivePurchaseOrder.mockResolvedValue({
      ...orderedOrder,
      received_quantity: 40,
      status: 'PARTIALLY_RECEIVED',
      version: 2,
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders purchase orders, restores URL filters and updates URL/query', async () => {
    renderPage('/ops/purchase-orders?status=ORDERED&sku_id=sku-1&page=2&sort=created_at');
    expect(await screen.findByTestId('purchase-order-card-po-ordered')).toBeInTheDocument();
    expect(inventoryMock.listPurchaseOrders).toHaveBeenCalledWith(
      {
        status: 'ORDERED',
        sku_id: 'sku-1',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=ORDERED&sku_id=sku-1&page=2&sort=created_at',
    );
    const orderedCard = screen.getByTestId('purchase-order-card-po-ordered');
    expect(orderedCard).toHaveTextContent('已下单');
    expect(orderedCard).toHaveTextContent('星曜手机');
    expect(orderedCard).toHaveTextContent('供应商：供应商甲');
    expect(orderedCard).toHaveTextContent('预计到货：2027-01-15');
    expect(orderedCard).toHaveTextContent('采购数量：100');
    expect(orderedCard).toHaveTextContent('已收数量：0');
    expect(orderedCard).toHaveTextContent('剩余未到：100');
    expect(screen.getByTestId('po-approval-link-po-ordered')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-po-1',
    );
    expect(screen.getByTestId('receive-po-po-ordered')).toBeInTheDocument();
    expect(screen.getByTestId('receive-po-po-partial')).toBeInTheDocument();
    expect(screen.getByTestId('purchase-order-card-po-partial')).toHaveTextContent(
      '剩余未到：30',
    );
    expect(screen.queryByTestId('receive-po-po-received')).not.toBeInTheDocument();
    expect(screen.queryByTestId('po-approval-link-po-partial')).not.toBeInTheDocument();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '筛选采购单状态' }));
    fireEvent.click(await screen.findByText('已取消'));
    await waitFor(() => expect(inventoryMock.listPurchaseOrders).toHaveBeenCalledTimes(2));
    expect(inventoryMock.listPurchaseOrders.mock.calls[1][0]).toMatchObject({
      status: 'CANCELLED',
      sku_id: 'sku-1',
      page: 1,
    });
    await waitFor(() =>
      expect(screen.getByTestId('location')).toHaveTextContent(
        'status=CANCELLED&sku_id=sku-1&sort=created_at',
      ),
    );
  });

  it('enforces read-only CS/APPROVER and blocks platform admin', async () => {
    setActor('CS');
    const first = renderPage();
    await screen.findByTestId('purchase-order-card-po-ordered');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('receive-po-po-ordered')).not.toBeInTheDocument();
    expect(screen.queryByTestId('receive-po-po-partial')).not.toBeInTheDocument();
    first.unmount();

    setActor('APPROVER');
    renderPage();
    await screen.findByTestId('purchase-order-card-po-ordered');
    expect(screen.queryByTestId('receive-po-po-ordered')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    inventoryMock.listPurchaseOrders.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入采购管理')).toBeInTheDocument();
    expect(inventoryMock.listPurchaseOrders).not.toHaveBeenCalled();
  });

  it('validates receipt quantity/note, retries same key on failure and refreshes status', async () => {
    inventoryMock.receivePurchaseOrder
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        ...orderedOrder,
        received_quantity: 40,
        status: 'PARTIALLY_RECEIVED',
        version: 2,
      });
    inventoryMock.listPurchaseOrders
      .mockResolvedValueOnce({
        items: [orderedOrder],
        total: 1,
        page: 1,
        page_size: 20,
      })
      .mockResolvedValueOnce({
        items: [{ ...orderedOrder, received_quantity: 40, status: 'PARTIALLY_RECEIVED', version: 2 }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    renderPage();
    await screen.findByTestId('receive-po-po-ordered');
    fireEvent.click(screen.getByTestId('receive-po-po-ordered'));
    expect(await screen.findByTestId('receive-purchase-order-modal')).toBeInTheDocument();
    expect(screen.getByTestId('receipt-remaining')).toHaveTextContent('剩余未到：100');
    fireEvent.click(screen.getByTestId('receipt-submit'));
    expect(await screen.findByTestId('receipt-validation-error')).toHaveTextContent('1 到 100');
    fireEvent.change(screen.getByTestId('receipt-quantity'), { target: { value: '101' } });
    fireEvent.click(screen.getByTestId('receipt-submit'));
    expect(await screen.findByTestId('receipt-validation-error')).toHaveTextContent('1 到 100');
    fireEvent.change(screen.getByTestId('receipt-quantity'), { target: { value: '40' } });
    fireEvent.change(screen.getByTestId('receipt-note'), {
      target: { value: 'x'.repeat(513) },
    });
    fireEvent.click(screen.getByTestId('receipt-submit'));
    expect(await screen.findByTestId('receipt-validation-error')).toHaveTextContent(
      '不能超过 512 个字符',
    );
    expect(inventoryMock.receivePurchaseOrder).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('receipt-note'), { target: { value: '  第一批  ' } });
    fireEvent.click(screen.getByTestId('receipt-submit'));
    fireEvent.click(screen.getByTestId('receipt-submit'));
    await waitFor(() => expect(inventoryMock.receivePurchaseOrder).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = inventoryMock.receivePurchaseOrder.mock.calls[0];
    expect(orderId).toBe('po-ordered');
    expect(body).toEqual({ quantity: 40, note: '第一批' });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    expect(await screen.findByTestId('receipt-error')).toHaveTextContent('当前业务状态');
    expect(screen.getByTestId('receive-purchase-order-modal')).toBeInTheDocument();
    expect(inventoryMock.listPurchaseOrders).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('receipt-submit'));
    await waitFor(() => expect(inventoryMock.receivePurchaseOrder).toHaveBeenCalledTimes(2));
    expect(inventoryMock.receivePurchaseOrder.mock.calls[1][2]).toBe(key);
    await waitFor(() => expect(inventoryMock.listPurchaseOrders).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('po-status-po-ordered')).toHaveTextContent('部分到货'),
    );
    expect(screen.getByTestId('purchase-orders-notice')).toHaveTextContent('到货确认成功');
    expect(screen.queryByTestId('receive-purchase-order-modal')).not.toBeInTheDocument();
    expect(screen.getByTestId('po-remaining-po-ordered')).toHaveTextContent('剩余未到：60');
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    inventoryMock.listPurchaseOrders.mockResolvedValueOnce({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderPage();
    expect(await screen.findByText('暂无采购单')).toBeInTheDocument();
    first.unmount();

    inventoryMock.listPurchaseOrders.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看采购单')).toBeInTheDocument();
    cleanup();

    inventoryMock.listPurchaseOrders
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [orderedOrder], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('采购单加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('purchase-order-card-po-ordered')).toBeInTheDocument();
  });
});
