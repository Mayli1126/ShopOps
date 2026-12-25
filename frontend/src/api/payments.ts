import { apiData } from './client';
import type {
  MockPaymentCallbackRequest,
  MockPaymentCallbackResponse,
  MockPaymentOutcome,
  Payment,
} from './types';

export interface PaymentRequestOptions {
  signal?: AbortSignal;
}

const NO_STORE_SCOPE = { storeScoped: false } as const;

export const paymentsApi = {
  /** D22: Omit channel so the backend selects its default MOCK adapter. */
  payOrder(
    orderId: string,
    idempotencyKey: string,
    options: PaymentRequestOptions = {},
  ): Promise<Payment> {
    return apiData<Payment>(`/api/mall/orders/${encodeURIComponent(orderId)}/pay`, {
      ...NO_STORE_SCOPE,
      method: 'POST',
      body: {},
      idempotencyKey,
      signal: options.signal,
    });
  },

  /**
   * D22 dev/test-only mock callback trigger. The backend builds and signs the
   * real callback internally; the frontend never calls /api/callbacks/payments
   * and never handles signing secrets.
   */
  triggerMockCallback(
    orderId: string,
    outcome: MockPaymentOutcome,
    idempotencyKey: string,
    options: PaymentRequestOptions = {},
  ): Promise<MockPaymentCallbackResponse> {
    const body: MockPaymentCallbackRequest = { outcome };
    return apiData<MockPaymentCallbackResponse>(
      `/api/mall/orders/${encodeURIComponent(orderId)}/pay/mock-callback`,
      {
        ...NO_STORE_SCOPE,
        method: 'POST',
        body,
        idempotencyKey,
        signal: options.signal,
      },
    );
  },
};
