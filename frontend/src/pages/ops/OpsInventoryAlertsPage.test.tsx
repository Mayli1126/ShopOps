import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { InventoryAlert } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsInventoryAlertsPage } from './OpsInventoryAlertsPage';

vi.mock('@/api/opsInventory', () => ({
  opsInventoryApi: {
    listAlerts: vi.fn(),
    ackAlert: vi.fn(),
    closeAlert: vi.fn(),
    listInventory: vi.fn(),
    getInventory: vi.fn(),
    listPolicies: vi.fn(),
    updatePolicy: vi.fn(),
    listPurchaseOrders: vi.fn(),
    receivePurchaseOrder: vi.fn(),
  },
}));

import { opsInventoryApi } from '@/api/opsInventory';

const inventoryMock = vi.mocked(opsInventoryApi);

const openAlert: InventoryAlert = {
  id: 'alert-open',
  store_id: 'store-1',
  sku_id: 'sku-1',
  alert_type: 'OUT_OF_STOCK',
  status: 'OPEN',
  severity: 'HIGH',
  evidence_json: { threshold: 10, available: 0, calculated_at: '2026-12-26T10:00:00' },
  active_key: 'sku-1:OUT_OF_STOCK',
  opened_at: '2026-12-26T10:00:00',
};

const acknowledgedAlert: InventoryAlert = {
  ...openAlert,
  id: 'alert-acked',
  alert_type: 'LOW_STOCK',
  status: 'ACKNOWLEDGED',
  severity: 'MEDIUM',
  evidence_json: { threshold: 15, available: 12 },
  acknowledged_at: '2026-12-26T10:05:00',
};

const closedAlert: InventoryAlert = {
  ...openAlert,
  id: 'alert-closed',
  alert_type: 'INVENTORY_INCONSISTENT',
  status: 'CLOSED',
  severity: 'LOW',
  evidence_json: { expected: 20, actual: 18 },
  closed_at: '2026-12-26T11:00:00',
  close_reason: '已人工校准',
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

function renderPage(entry = '/ops/inventory/alerts') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/inventory/alerts"
          element={
            <>
              <OpsInventoryAlertsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsInventoryAlertsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    inventoryMock.listAlerts.mockResolvedValue({
      items: [openAlert, acknowledgedAlert, closedAlert],
      total: 3,
      page: 1,
      page_size: 20,
    });
    inventoryMock.ackAlert.mockResolvedValue({
      ...openAlert,
      status: 'ACKNOWLEDGED',
      acknowledged_at: '2026-12-26T10:05:00',
    });
    inventoryMock.closeAlert.mockResolvedValue({
      ...acknowledgedAlert,
      status: 'CLOSED',
      closed_at: '2026-12-26T11:00:00',
      close_reason: '已人工校准',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders alerts, evidence, state matrix and URL query restoration', async () => {
    renderPage(
      '/ops/inventory/alerts?status=OPEN&alert_type=OUT_OF_STOCK&sku_id=sku-1&page=2&sort=created_at',
    );
    expect(await screen.findByTestId('inventory-alert-card-alert-open')).toBeInTheDocument();
    expect(inventoryMock.listAlerts).toHaveBeenCalledWith(
      {
        status: 'OPEN',
        alert_type: 'OUT_OF_STOCK',
        sku_id: 'sku-1',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=OPEN&alert_type=OUT_OF_STOCK&sku_id=sku-1&page=2&sort=created_at',
    );
    const openCard = screen.getByTestId('inventory-alert-card-alert-open');
    expect(openCard).toHaveTextContent('待处理');
    expect(openCard).toHaveTextContent('缺货');
    expect(openCard).toHaveTextContent('严重度：高 / HIGH');
    expect(openCard).toHaveTextContent('SKU：sku-1');
    expect(screen.getByTestId('alert-evidence-alert-open')).toHaveTextContent('"threshold": 10');
    expect(screen.getByTestId('ack-alert-alert-open')).toBeInTheDocument();
    expect(screen.getByTestId('close-alert-alert-open')).toBeInTheDocument();

    const ackedCard = screen.getByTestId('inventory-alert-card-alert-acked');
    expect(ackedCard).toHaveTextContent('已确认');
    expect(screen.queryByTestId('ack-alert-alert-acked')).not.toBeInTheDocument();
    expect(screen.getByTestId('close-alert-alert-acked')).toBeInTheDocument();

    const closedCard = screen.getByTestId('inventory-alert-card-alert-closed');
    expect(closedCard).toHaveTextContent('已关闭');
    expect(closedCard).toHaveTextContent('关闭原因：已人工校准');
    expect(screen.queryByTestId('ack-alert-alert-closed')).not.toBeInTheDocument();
    expect(screen.queryByTestId('close-alert-alert-closed')).not.toBeInTheDocument();
  });

  it('enforces read-only CS/APPROVER and blocks platform admin', async () => {
    setActor('CS');
    const first = renderPage();
    await screen.findByTestId('inventory-alert-card-alert-open');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('ack-alert-alert-open')).not.toBeInTheDocument();
    expect(screen.queryByTestId('close-alert-alert-open')).not.toBeInTheDocument();
    first.unmount();

    setActor('APPROVER');
    renderPage();
    await screen.findByTestId('inventory-alert-card-alert-open');
    expect(screen.queryByTestId('ack-alert-alert-open')).not.toBeInTheDocument();
    expect(screen.queryByTestId('close-alert-alert-open')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    inventoryMock.listAlerts.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入库存管理')).toBeInTheDocument();
    expect(inventoryMock.listAlerts).not.toHaveBeenCalled();
  });

  it('acks OPEN alert with idempotency key retry and refreshes status', async () => {
    inventoryMock.ackAlert
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        ...openAlert,
        status: 'ACKNOWLEDGED',
        acknowledged_at: '2026-12-26T10:05:00',
      });
    inventoryMock.listAlerts
      .mockResolvedValueOnce({ items: [openAlert], total: 1, page: 1, page_size: 20 })
      .mockResolvedValueOnce({
        items: [{ ...openAlert, status: 'ACKNOWLEDGED', acknowledged_at: '2026-12-26T10:05:00' }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    renderPage();
    await screen.findByTestId('ack-alert-alert-open');
    fireEvent.click(screen.getByTestId('ack-alert-alert-open'));
    fireEvent.click(screen.getByTestId('ack-alert-alert-open'));
    await waitFor(() => expect(inventoryMock.ackAlert).toHaveBeenCalledTimes(1));
    const [alertId, key] = inventoryMock.ackAlert.mock.calls[0];
    expect(alertId).toBe('alert-open');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('inventory-alert-action-error')).toHaveTextContent(
      '当前业务状态',
    );
    expect(inventoryMock.listAlerts).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('ack-alert-alert-open'));
    await waitFor(() => expect(inventoryMock.ackAlert).toHaveBeenCalledTimes(2));
    expect(inventoryMock.ackAlert.mock.calls[1][1]).toBe(key!);
    await waitFor(() => expect(inventoryMock.listAlerts).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('alert-status-alert-open')).toHaveTextContent('已确认'),
    );
    expect(screen.getByTestId('inventory-alerts-notice')).toHaveTextContent('预警已确认');
    expect(screen.queryByTestId('ack-alert-alert-open')).not.toBeInTheDocument();
    expect(screen.getByTestId('close-alert-alert-open')).toBeInTheDocument();
  });

  it('validates and submits alert close reason with idempotency key retry and refresh', async () => {
    inventoryMock.closeAlert
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        ...acknowledgedAlert,
        status: 'CLOSED',
        closed_at: '2026-12-26T11:00:00',
        close_reason: '已人工校准',
      });
    inventoryMock.listAlerts
      .mockResolvedValueOnce({ items: [acknowledgedAlert], total: 1, page: 1, page_size: 20 })
      .mockResolvedValueOnce({
        items: [{ ...acknowledgedAlert, status: 'CLOSED', close_reason: '已人工校准' }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    renderPage();
    await screen.findByTestId('close-alert-alert-acked');
    fireEvent.click(screen.getByTestId('close-alert-alert-acked'));
    expect(await screen.findByTestId('alert-close-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('alert-close-submit'));
    expect(await screen.findByTestId('alert-close-validation-error')).toHaveTextContent(
      '请填写关闭原因',
    );
    fireEvent.change(screen.getByTestId('alert-close-reason'), {
      target: { value: 'x'.repeat(256) },
    });
    fireEvent.click(screen.getByTestId('alert-close-submit'));
    expect(await screen.findByTestId('alert-close-validation-error')).toHaveTextContent(
      '不能超过 255 个字符',
    );
    expect(inventoryMock.closeAlert).not.toHaveBeenCalled();

    fireEvent.change(screen.getByTestId('alert-close-reason'), {
      target: { value: '  已人工校准  ' },
    });
    fireEvent.click(screen.getByTestId('alert-close-submit'));
    fireEvent.click(screen.getByTestId('alert-close-submit'));
    await waitFor(() => expect(inventoryMock.closeAlert).toHaveBeenCalledTimes(1));
    const [alertId, body, key] = inventoryMock.closeAlert.mock.calls[0];
    expect(alertId).toBe('alert-acked');
    expect(body).toEqual({ reason: '已人工校准' });
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('alert-close-error')).toHaveTextContent('当前业务状态');
    expect(screen.getByTestId('alert-close-modal')).toBeInTheDocument();
    expect(inventoryMock.listAlerts).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('alert-close-submit'));
    await waitFor(() => expect(inventoryMock.closeAlert).toHaveBeenCalledTimes(2));
    expect(inventoryMock.closeAlert.mock.calls[1][2]).toBe(key!);
    await waitFor(() => expect(inventoryMock.listAlerts).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('alert-status-alert-acked')).toHaveTextContent('已关闭'),
    );
    expect(screen.getByTestId('inventory-alerts-notice')).toHaveTextContent('预警已关闭');
    expect(screen.queryByTestId('alert-close-modal')).not.toBeInTheDocument();
    expect(screen.queryByTestId('close-alert-alert-acked')).not.toBeInTheDocument();
  });

  it('shows empty, forbidden and recoverable error states', async () => {
    inventoryMock.listAlerts.mockResolvedValueOnce({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    const first = renderPage();
    expect(await screen.findByText('暂无库存预警')).toBeInTheDocument();
    first.unmount();

    inventoryMock.listAlerts.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderPage();
    expect(await screen.findByText('无权查看库存预警')).toBeInTheDocument();
    cleanup();

    inventoryMock.listAlerts
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue({ items: [openAlert], total: 1, page: 1, page_size: 20 });
    renderPage();
    expect(await screen.findByText('库存预警加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('inventory-alert-card-alert-open')).toBeInTheDocument();
  });
});
