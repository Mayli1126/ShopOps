import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type {
  MockPaymentCallbackResponse,
  Order,
  Payment,
  PaymentSummary,
} from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { OrderPaymentPanel } from './OrderPaymentPanel';

vi.mock('@/api/payments', () => ({
  paymentsApi: {
    payOrder: vi.fn(),
    triggerMockCallback: vi.fn(),
  },
}));

import { paymentsApi } from '@/api/payments';

const paymentsMock = vi.mocked(paymentsApi);

function summary(overrides: Partial<PaymentSummary> = {}): PaymentSummary {
  return {
    id: 'payment-1',
    order_id: 'order-1',
    amount_cents: 10400,
    attempt_no: 1,
    status: 'PENDING',
    channel: 'MOCK',
    paid_at: null,
    mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
    ...overrides,
  };
}

function order(overrides: Partial<Order> = {}): Order {
  return {
    id: 'order-1',
    store_id: 'store-1',
    user_id: 'user-1',
    order_source: 'NORMAL',
    status: 'PENDING_PAYMENT',
    payable_cents: 10400,
    payment_deadline_at: '2999-01-01T00:00:00Z',
    ...overrides,
  };
}

const pendingPayment: Payment = {
  id: 'payment-1',
  order_id: 'order-1',
  amount_cents: 10400,
  attempt_no: 1,
  status: 'PENDING',
  channel: 'MOCK',
  mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
};

const mockSuccessResponse: MockPaymentCallbackResponse = {
  callback_id: 'callback-secret-id',
  order_id: 'order-1',
  payment_id: 'payment-1',
  attempt_no: 1,
  payment_status: 'SUCCEEDED',
  order_status: 'PAID',
  outcome: 'PROCESSED',
};

const mockFailedResponse: MockPaymentCallbackResponse = {
  ...mockSuccessResponse,
  callback_id: 'callback-failed-id',
  payment_status: 'FAILED',
  order_status: 'PENDING_PAYMENT',
};

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function renderPanel(panelOrder: Order, onChanged = vi.fn()) {
  const view = render(<OrderPaymentPanel order={panelOrder} onChanged={onChanged} />);
  return { ...view, onChanged };
}

describe('OrderPaymentPanel (D22)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'user-1', username: 'consumer', platform_role: 'NONE' },
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('shows pay button for unpaid order, prevents double submit and uses one UUIDv7 key', async () => {
    const pending = deferred<Payment>();
    paymentsMock.payOrder.mockReturnValueOnce(pending.promise);
    const { onChanged } = renderPanel(order());

    expect(screen.getByTestId('payment-status-tag')).toHaveTextContent('尚未发起支付');
    expect(screen.getByTestId('payment-amount')).toHaveTextContent('应付金额：¥104.00');
    expect(screen.getByTestId('payment-attempt')).toHaveTextContent('尝试次数：—');
    expect(screen.getByTestId('payment-deadline')).toHaveTextContent('支付截止');
    expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();

    const button = screen.getByTestId('pay-order-button');
    expect(button).toHaveTextContent('去支付');
    fireEvent.click(button);
    fireEvent.click(button);
    await waitFor(() => expect(paymentsMock.payOrder).toHaveBeenCalledTimes(1));
    const [orderId, key] = paymentsMock.payOrder.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    pending.resolve(pendingPayment);
    expect(await screen.findByTestId('payment-notice')).toHaveTextContent('支付请求已受理');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  });

  it('shows mock success/failed only for available mock pending payment and does not expose callback id', async () => {
    const pending = deferred<MockPaymentCallbackResponse>();
    paymentsMock.triggerMockCallback.mockReturnValueOnce(pending.promise);
    const { onChanged } = renderPanel(order({ latest_payment: summary() }));

    expect(screen.getByTestId('payment-status-tag')).toHaveTextContent('支付处理中');
    expect(screen.getByTestId('payment-attempt')).toHaveTextContent('尝试次数：1');
    expect(screen.getByTestId('mock-pay-success')).toHaveTextContent('模拟支付成功');
    expect(screen.getByTestId('mock-pay-failed')).toHaveTextContent('模拟支付失败');
    expect(screen.queryByTestId('pay-order-button')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('mock-pay-success'));
    fireEvent.click(screen.getByTestId('mock-pay-success'));
    await waitFor(() => expect(paymentsMock.triggerMockCallback).toHaveBeenCalledTimes(1));
    const [orderId, outcome, key] = paymentsMock.triggerMockCallback.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(outcome).toBe('SUCCESS');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');

    pending.resolve(mockSuccessResponse);
    expect(await screen.findByTestId('payment-notice')).toHaveTextContent('支付成功');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
    expect(document.body.textContent).not.toContain('callback-secret-id');
  });

  it('supports failed mock outcome and reuses the same key after failed trigger retry', async () => {
    paymentsMock.triggerMockCallback
      .mockRejectedValueOnce(new ApiError({ code: 'REQUEST_IN_PROGRESS', httpStatus: 409 }))
      .mockResolvedValueOnce(mockFailedResponse);
    const { onChanged } = renderPanel(
      order({
        latest_payment: summary({
          mock_payment: { available: true, provider: 'mock', outcomes: ['FAILED'] },
        }),
      }),
    );

    expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();
    fireEvent.click(screen.getByTestId('mock-pay-failed'));
    expect(await screen.findByTestId('mock-pay-error')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('mock-pay-failed'));
    await waitFor(() => expect(paymentsMock.triggerMockCallback).toHaveBeenCalledTimes(2));
    expect(paymentsMock.triggerMockCallback.mock.calls[0][2]).toBe(
      paymentsMock.triggerMockCallback.mock.calls[1][2],
    );
    expect(paymentsMock.triggerMockCallback.mock.calls[0][1]).toBe('FAILED');
    expect(await screen.findByTestId('payment-notice')).toHaveTextContent('支付失败');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
    expect(document.body.textContent).not.toContain('callback-failed-id');
  });

  it('reuses pay key on failure retry and refreshes automatically on PAYMENT_TIMEOUT', async () => {
    paymentsMock.payOrder
      .mockRejectedValueOnce(new ApiError({ code: 'REQUEST_IN_PROGRESS', httpStatus: 409 }))
      .mockResolvedValueOnce(pendingPayment);
    const { onChanged } = renderPanel(order());
    fireEvent.click(screen.getByTestId('pay-order-button'));
    expect(await screen.findByTestId('pay-order-error')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('pay-order-button'));
    await waitFor(() => expect(paymentsMock.payOrder).toHaveBeenCalledTimes(2));
    expect(paymentsMock.payOrder.mock.calls[0][1]).toBe(paymentsMock.payOrder.mock.calls[1][1]);
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  });

  it('refreshes and shows error when PAYMENT_TIMEOUT is returned', async () => {
    paymentsMock.payOrder.mockRejectedValueOnce(
      new ApiError({ code: 'PAYMENT_TIMEOUT', httpStatus: 409 }),
    );
    const { onChanged } = renderPanel(order());
    fireEvent.click(screen.getByTestId('pay-order-button'));
    expect(await screen.findByTestId('pay-order-error')).toHaveTextContent('订单已超过支付期限');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  });

  it('renders the full D22 button/status matrix and hides actions for non-owner/terminal/expired', () => {
    const cases: Array<[Order, string | null, string | null]> = [
      [order({ latest_payment: summary({ status: 'FAILED' }) }), '重新支付', null],
      [order({ latest_payment: summary({ status: 'TIMEOUT' }) }), '重新支付', null],
      [
        order({ latest_payment: summary({ status: 'PENDING', mock_payment: null }) }),
        null,
        null,
      ],
      [
        order({
          latest_payment: summary({
            status: 'PENDING',
            mock_payment: { available: false, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
          }),
        }),
        null,
        null,
      ],
      [order({ latest_payment: summary({ status: 'SUCCEEDED' }) }), null, 'payment-awaiting-refresh'],
      [
        order({ payment_deadline_at: '2000-01-01T00:00:00Z' }),
        null,
        'payment-expired',
      ],
      [order({ status: 'PAID', latest_payment: summary({ status: 'SUCCEEDED' }) }), null, null],
      [order({ status: 'CANCELLED', payment_deadline_at: '2999-01-01T00:00:00Z' }), null, 'payment-cancelled'],
      [order({ status: 'SHIPPED' }), null, null],
    ];
    const onChanged = vi.fn();
    for (const [panelOrder, payLabel, alertTestId] of cases) {
      const view = renderPanel(panelOrder, onChanged);
      const payButton = screen.queryByTestId('pay-order-button');
      if (payLabel) {
        expect(payButton, JSON.stringify(panelOrder.status)).toHaveTextContent(payLabel);
      } else {
        expect(payButton, JSON.stringify(panelOrder.status)).not.toBeInTheDocument();
      }
      expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();
      if (alertTestId) {
        expect(screen.getByTestId(alertTestId)).toBeInTheDocument();
      }
      view.unmount();
    }
  });

  it('hides payment actions for non-owner orders even if status is pending', () => {
    renderPanel(order({ user_id: 'other-user' }));
    expect(screen.queryByTestId('pay-order-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('mock-pay-success')).not.toBeInTheDocument();
    expect(screen.getByText('仅订单本人可以发起支付或模拟支付')).toBeInTheDocument();
  });
});
