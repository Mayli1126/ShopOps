import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Notification } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsNotificationsPage } from './OpsNotificationsPage';

vi.mock('@/api/notifications', () => ({
  opsNotificationsApi: {
    list: vi.fn(),
    markRead: vi.fn(),
  },
  notificationsApi: {},
}));

import { opsNotificationsApi } from '@/api/notifications';

const notificationsMock = vi.mocked(opsNotificationsApi);

const sentNotification: Notification = {
  id: 'notif-ops-1',
  store_id: 'store-1',
  user_id: null,
  audience: 'STORE_OPS',
  notification_type: 'ANOMALY_OPENED',
  title: '新异常工单',
  content: '订单存在延迟发货异常',
  status: 'SENT',
  read_at: null,
  created_at: '2026-12-26T10:00:00',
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

function renderPage(entry = '/ops/notifications') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/notifications"
          element={
            <>
              <OpsNotificationsPage />
              <LocationProbe />
            </>
          }
        />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsNotificationsPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    notificationsMock.list.mockResolvedValue({
      items: [sentNotification],
      total: 1,
      page: 1,
      page_size: 20,
    });
    notificationsMock.markRead.mockResolvedValue({
      ...sentNotification,
      status: 'READ',
      read_at: '2026-12-26T11:00:00',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders store ops notifications, restores URL filters and blocks platform admin', async () => {
    renderPage('/ops/notifications?status=SENT&page=2&sort=created_at');
    expect(await screen.findByTestId('ops-notification-card-notif-ops-1')).toBeInTheDocument();
    expect(notificationsMock.list).toHaveBeenCalledWith(
      { status: 'SENT', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=SENT&page=2&sort=created_at',
    );
    expect(screen.getByTestId('ops-notification-card-notif-ops-1')).toHaveTextContent('新异常工单');
    expect(screen.getByTestId('ops-notification-status-notif-ops-1')).toHaveTextContent('已发送');
    expect(screen.getByTestId('ops-mark-read-notif-ops-1')).toBeInTheDocument();
    cleanup();

    setActor('CS');
    renderPage();
    await screen.findByTestId('ops-notification-card-notif-ops-1');
    cleanup();

    setActor('APPROVER');
    renderPage();
    await screen.findByTestId('ops-notification-card-notif-ops-1');
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    notificationsMock.list.mockClear();
    renderPage();
    expect(await screen.findByText('平台管理员不进入内部通知')).toBeInTheDocument();
    expect(notificationsMock.list).not.toHaveBeenCalled();
  });

  it('marks notification read with same-key retry and refreshes status', async () => {
    notificationsMock.markRead
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        ...sentNotification,
        status: 'READ',
        read_at: '2026-12-26T11:00:00',
      });
    notificationsMock.list
      .mockResolvedValueOnce({
        items: [sentNotification],
        total: 1,
        page: 1,
        page_size: 20,
      })
      .mockResolvedValueOnce({
        items: [{ ...sentNotification, status: 'READ', read_at: '2026-12-26T11:00:00' }],
        total: 1,
        page: 1,
        page_size: 20,
      });
    renderPage();
    await screen.findByTestId('ops-mark-read-notif-ops-1');
    fireEvent.click(screen.getByTestId('ops-mark-read-notif-ops-1'));
    fireEvent.click(screen.getByTestId('ops-mark-read-notif-ops-1'));
    await waitFor(() => expect(notificationsMock.markRead).toHaveBeenCalledTimes(1));
    const [notificationId, key] = notificationsMock.markRead.mock.calls[0];
    expect(notificationId).toBe('notif-ops-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('ops-mark-read-error-notif-ops-1')).toHaveTextContent(
      '当前业务状态',
    );
    expect(notificationsMock.list).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('ops-mark-read-notif-ops-1'));
    await waitFor(() => expect(notificationsMock.markRead).toHaveBeenCalledTimes(2));
    expect(notificationsMock.markRead.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(notificationsMock.list).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('ops-notification-status-notif-ops-1')).toHaveTextContent('已读'),
    );
    expect(screen.queryByTestId('ops-mark-read-notif-ops-1')).not.toBeInTheDocument();
  });
});
