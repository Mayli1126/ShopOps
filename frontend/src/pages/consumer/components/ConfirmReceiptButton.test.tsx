import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Order } from '@/api/types';
import { ConfirmReceiptButton } from './ConfirmReceiptButton';

vi.mock('@/api/logistics', () => ({
  logisticsApi: {
    confirmReceipt: vi.fn(),
  },
}));

import { logisticsApi } from '@/api/logistics';

const logisticsMock = vi.mocked(logisticsApi);

const completedOrder: Order = {
  id: 'order-1',
  order_source: 'NORMAL',
  status: 'COMPLETED',
  payable_cents: 100,
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

describe('ConfirmReceiptButton', () => {
  beforeEach(() => vi.clearAllMocks());
  afterEach(() => cleanup());

  it('confirms receipt once with a UUIDv7 key and refreshes order', async () => {
    const pending = deferred<Order>();
    logisticsMock.confirmReceipt.mockReturnValueOnce(pending.promise);
    const onConfirmed = vi.fn();
    render(<ConfirmReceiptButton orderId="order-1" onConfirmed={onConfirmed} />);

    fireEvent.click(screen.getByTestId('confirm-receipt-button'));
    fireEvent.click(await screen.findByRole('button', { name: /^确\s*认$/ }));
    await waitFor(() => expect(logisticsMock.confirmReceipt).toHaveBeenCalledTimes(1));
    const [orderId, key] = logisticsMock.confirmReceipt.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    pending.resolve(completedOrder);
    await waitFor(() => expect(onConfirmed).toHaveBeenCalledTimes(1));
  });

  it('reuses the same key after failure and shows conflict error', async () => {
    logisticsMock.confirmReceipt
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(completedOrder);
    const onConfirmed = vi.fn();
    render(<ConfirmReceiptButton orderId="order-1" onConfirmed={onConfirmed} />);

    fireEvent.click(screen.getByTestId('confirm-receipt-button'));
    fireEvent.click(await screen.findByRole('button', { name: /^确\s*认$/ }));
    expect(await screen.findByTestId('confirm-receipt-error')).toHaveTextContent(
      '当前业务状态不允许',
    );
    expect(onConfirmed).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('confirm-receipt-button'));
    fireEvent.click(await screen.findByRole('button', { name: /^确\s*认$/ }));
    await waitFor(() => expect(logisticsMock.confirmReceipt).toHaveBeenCalledTimes(2));
    expect(logisticsMock.confirmReceipt.mock.calls[0][1]).toBe(
      logisticsMock.confirmReceipt.mock.calls[1][1],
    );
    await waitFor(() => expect(onConfirmed).toHaveBeenCalledTimes(1));
  });
});
