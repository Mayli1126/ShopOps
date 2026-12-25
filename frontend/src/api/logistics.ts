import { apiData } from './client';
import type { Logistics, Order, Review } from './types';

export interface LogisticsRequestOptions {
  signal?: AbortSignal;
}

export interface ReviewCreateInput {
  order_item_id: string;
  rating: number;
  content?: string;
  images?: string[];
}

const NO_STORE_SCOPE = { storeScoped: false } as const;

export const logisticsApi = {
  getOrderLogistics(
    orderId: string,
    options: LogisticsRequestOptions = {},
  ): Promise<Logistics> {
    return apiData<Logistics>(`/api/mall/orders/${encodeURIComponent(orderId)}/logistics`, {
      ...NO_STORE_SCOPE,
      signal: options.signal,
    });
  },

  confirmReceipt(
    orderId: string,
    idempotencyKey: string,
    options: LogisticsRequestOptions = {},
  ): Promise<Order> {
    return apiData<Order>(
      `/api/mall/orders/${encodeURIComponent(orderId)}/confirm-receipt`,
      {
        ...NO_STORE_SCOPE,
        method: 'POST',
        idempotencyKey,
        signal: options.signal,
      },
    );
  },

  createReview(
    orderId: string,
    body: ReviewCreateInput,
    idempotencyKey: string,
    options: LogisticsRequestOptions = {},
  ): Promise<Review> {
    return apiData<Review>(`/api/mall/orders/${encodeURIComponent(orderId)}/reviews`, {
      ...NO_STORE_SCOPE,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },
};
