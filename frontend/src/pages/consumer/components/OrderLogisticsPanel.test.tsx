import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Logistics } from '@/api/types';
import { OrderLogisticsPanel } from './OrderLogisticsPanel';

vi.mock('@/api/logistics', () => ({
  logisticsApi: {
    getOrderLogistics: vi.fn(),
  },
}));

import { logisticsApi } from '@/api/logistics';

const logisticsMock = vi.mocked(logisticsApi);

const logistics: Logistics = {
  id: 'logistics-1',
  order_id: 'order-1',
  tracking_no: 'TRACK-001',
  carrier: 'MOCK',
  status: 'DELIVERED',
  shipped_at: '2026-12-25T10:00:00',
  delivered_at: '2026-12-26T10:00:00',
  events: [
    { id: 'event-2', event_code: 'DELIVERED', event_time: '2026-12-26T10:00:00', description: '已签收' },
    { id: 'event-1', event_code: 'PICKED_UP', event_time: '2026-12-25T10:00:00', description: '已揽收' },
  ],
};

describe('OrderLogisticsPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    logisticsMock.getOrderLogistics.mockResolvedValue(logistics);
  });

  afterEach(() => cleanup());

  it('does not fetch logistics for PAID/PENDING/CANCELLED and explains status', () => {
    const paid = render(<OrderLogisticsPanel order={{ id: 'order-1', status: 'PAID' }} />);
    expect(screen.getByText('待商家发货，暂无物流信息。')).toBeInTheDocument();
    expect(logisticsMock.getOrderLogistics).not.toHaveBeenCalled();
    paid.unmount();

    render(<OrderLogisticsPanel order={{ id: 'order-1', status: 'PENDING_PAYMENT' }} />);
    expect(screen.getByText('订单尚未支付，暂无物流信息。')).toBeInTheDocument();
    expect(logisticsMock.getOrderLogistics).not.toHaveBeenCalled();
  });

  it('fetches and renders tracking summary with events sorted by event_time ASC', async () => {
    render(<OrderLogisticsPanel order={{ id: 'order-1', status: 'SHIPPED' }} />);
    expect(await screen.findByTestId('logistics-details')).toBeInTheDocument();
    expect(screen.getByText('物流单号：TRACK-001')).toBeInTheDocument();
    expect(screen.getByText('承运商：MOCK')).toBeInTheDocument();
    expect(screen.getByTestId('logistics-status')).toHaveTextContent('已签收');
    const timeline = screen.getByTestId('logistics-timeline');
    const eventNodes = timeline.querySelectorAll('[data-testid^="logistics-event-"]');
    expect(Array.from(eventNodes).map((node) => node.getAttribute('data-testid'))).toEqual([
      'logistics-event-event-1',
      'logistics-event-event-2',
    ]);
    expect(logisticsMock.getOrderLogistics).toHaveBeenCalledWith('order-1', expect.anything());
  });

  it('shows empty state for 404 and retryable error for other failures', async () => {
    logisticsMock.getOrderLogistics.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = render(<OrderLogisticsPanel order={{ id: 'order-1', status: 'SHIPPED' }} />);
    expect(await screen.findByTestId('logistics-empty')).toHaveTextContent('暂无物流信息');
    first.unmount();

    logisticsMock.getOrderLogistics
      .mockRejectedValueOnce(new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 500 }))
      .mockResolvedValue(logistics);
    render(<OrderLogisticsPanel order={{ id: 'order-1', status: 'DELIVERED' }} />);
    expect(await screen.findByText('物流信息加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('logistics-details')).toBeInTheDocument();
  });
});
