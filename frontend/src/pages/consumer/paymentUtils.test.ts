import { describe, expect, it } from 'vitest';
import type { Order, Payment, PaymentSummary } from '@/api/types';
import {
  getMockPaymentOutcomes,
  getPaymentUiState,
  isPaymentExpired,
  latestPaymentSummary,
  mockPaymentOutcomeLabel,
  paymentStatusColor,
  paymentStatusLabel,
} from './consumerUtils';

function summary(overrides: Partial<PaymentSummary> = {}): PaymentSummary {
  return {
    id: 'pay-1',
    order_id: 'order-1',
    amount_cents: 1000,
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
    order_source: 'NORMAL',
    status: 'PENDING_PAYMENT',
    payable_cents: 1000,
    payment_deadline_at: '2999-01-01T00:00:00Z',
    ...overrides,
  };
}

describe('payment utilities (D22)', () => {
  it('prefers latest_payment and derives a safe summary from payments without internal fields', () => {
    const payment: Payment = {
      id: 'pay-2',
      order_id: 'order-1',
      amount_cents: 1000,
      attempt_no: 2,
      status: 'FAILED',
      channel: 'MOCK',
      external_payment_no: 'ext-secret',
      callback_id: 'cb-secret',
      mock_payment: { available: true, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
    };
    const derived = latestPaymentSummary(
      order({ payments: [{ ...payment, id: 'pay-1', attempt_no: 1 }, payment] }),
    );
    expect(derived).toMatchObject({ id: 'pay-2', attempt_no: 2, status: 'FAILED' });
    expect(JSON.stringify(derived)).not.toContain('ext-secret');
    expect(JSON.stringify(derived)).not.toContain('cb-secret');

    const explicit = summary({ id: 'latest' });
    expect(latestPaymentSummary(order({ latest_payment: explicit }))).toBe(explicit);
    expect(latestPaymentSummary(order({ payments: [] }))).toBeNull();
  });

  it('compares deadline to client time for UI hints only', () => {
    expect(isPaymentExpired(order({ payment_deadline_at: '2000-01-01T00:00:00Z' }))).toBe(true);
    expect(isPaymentExpired(order({ payment_deadline_at: '2999-01-01T00:00:00Z' }))).toBe(false);
    expect(isPaymentExpired(order({ payment_deadline_at: undefined }))).toBe(false);
    expect(isPaymentExpired(order({ payment_deadline_at: 'not-a-date' }))).toBe(false);
  });

  it('derives the D22 payment button state matrix', () => {
    const now = Date.parse('2026-12-25T10:00:00Z');
    const future = { ...order(), payment_deadline_at: '2999-01-01T00:00:00Z' };
    const past = { ...order(), payment_deadline_at: '2000-01-01T00:00:00Z' };
    expect(getPaymentUiState(future, null, now)).toBe('pay');
    expect(getPaymentUiState(future, summary({ status: 'FAILED' }), now)).toBe('repay');
    expect(getPaymentUiState(future, summary({ status: 'TIMEOUT' }), now)).toBe('repay');
    expect(getPaymentUiState(future, summary({ status: 'PENDING' }), now)).toBe('pending_payment');
    expect(getPaymentUiState(future, summary({ status: 'SUCCEEDED' }), now)).toBe(
      'awaiting_refresh',
    );
    expect(getPaymentUiState(future, summary({ status: 'CANCELLED' }), now)).toBe('cancelled');
    expect(getPaymentUiState(past, null, now)).toBe('expired');
    expect(getPaymentUiState({ ...future, status: 'PAID' }, null, now)).toBe('paid');
    expect(getPaymentUiState({ ...future, status: 'CANCELLED' }, null, now)).toBe('cancelled');
    expect(getPaymentUiState({ ...future, status: 'SHIPPED' }, null, now)).toBe('none');
  });

  it('shows mock outcomes only for backend-declared available mock payments in pending unexpired orders', () => {
    const future = { ...order(), payment_deadline_at: '2999-01-01T00:00:00Z' };
    const pending = summary({ status: 'PENDING' });
    expect(getMockPaymentOutcomes(future, pending)).toEqual(['SUCCESS', 'FAILED']);
    expect(
      getMockPaymentOutcomes(future, summary({ status: 'PENDING', mock_payment: null })),
    ).toEqual([]);
    expect(
      getMockPaymentOutcomes(
        future,
        summary({
          status: 'PENDING',
          mock_payment: { available: false, provider: 'mock', outcomes: ['SUCCESS', 'FAILED'] },
        }),
      ),
    ).toEqual([]);
    expect(getMockPaymentOutcomes({ ...future, status: 'PAID' }, pending)).toEqual([]);
    expect(getMockPaymentOutcomes(future, summary({ status: 'FAILED' }))).toEqual([]);
    expect(
      getMockPaymentOutcomes(
        { ...future, payment_deadline_at: '2000-01-01T00:00:00Z' },
        pending,
      ),
    ).toEqual([]);
    expect(
      getMockPaymentOutcomes(
        future,
        summary({
          status: 'PENDING',
          mock_payment: {
            available: true,
            provider: 'mock',
            outcomes: ['SUCCESS'],
          },
        }),
      ),
    ).toEqual(['SUCCESS']);
    expect(mockPaymentOutcomeLabel('SUCCESS')).toBe('模拟支付成功');
    expect(mockPaymentOutcomeLabel('FAILED')).toBe('模拟支付失败');
    expect(paymentStatusLabel('SUCCEEDED')).toBe('支付成功');
    expect(paymentStatusColor('FAILED')).toBe('red');
  });
});
