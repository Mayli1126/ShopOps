import { apiData } from './client';
import type {
  Address,
  Cart,
  CartItem,
  CheckoutPreview,
  OperationAccepted,
  Order,
  PageData,
} from './types';

export interface ConsumerRequestOptions {
  signal?: AbortSignal;
}

export interface AddressListQuery {
  page?: number;
  page_size?: number;
}

export interface AddressInput {
  recipient: string;
  phone: string;
  province: string;
  city: string;
  district?: string;
  detail: string;
  is_default?: boolean;
}

export interface OrderListQuery {
  status?: string;
  from?: string;
  to?: string;
  page?: number;
  page_size?: number;
  sort?: 'created_at' | '-created_at';
}

export interface CheckoutPayload {
  store_id: string;
  address_id: string;
  cart_item_ids?: string[];
}

export interface CartItemInput {
  store_id: string;
  sku_id: string;
  quantity: number;
}

export interface CartItemUpdateInput {
  quantity?: number;
  selected?: boolean;
}

const AUTH_OPTIONS = { storeScoped: false } as const;

function positiveInt(value: number | undefined): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 1;
}

function pageQuery(path: string, query?: AddressListQuery): string {
  const params = new URLSearchParams();
  if (positiveInt(query?.page)) params.set('page', String(query.page));
  if (positiveInt(query?.page_size)) params.set('page_size', String(query.page_size));
  const suffix = params.toString();
  return suffix ? `${path}?${suffix}` : path;
}

export function buildOrderListQuery(query: OrderListQuery = {}): string {
  const params = new URLSearchParams();
  if (query.status?.trim()) params.set('status', query.status.trim());
  if (query.from?.trim()) params.set('from', query.from.trim());
  if (query.to?.trim()) params.set('to', query.to.trim());
  if (positiveInt(query.page)) params.set('page', String(query.page));
  if (positiveInt(query.page_size)) params.set('page_size', String(query.page_size));
  if (query.sort === 'created_at' || query.sort === '-created_at') params.set('sort', query.sort);
  const suffix = params.toString();
  return suffix ? `/api/mall/orders?${suffix}` : '/api/mall/orders';
}

export const consumerApi = {
  getCart(storeId: string, options: ConsumerRequestOptions = {}): Promise<Cart> {
    const params = new URLSearchParams({ store_id: storeId });
    return apiData<Cart>(`/api/mall/cart?${params.toString()}`, {
      ...AUTH_OPTIONS,
      signal: options.signal,
    });
  },

  addCartItem(body: CartItemInput, options: ConsumerRequestOptions = {}): Promise<CartItem> {
    return apiData<CartItem>('/api/mall/cart/items', {
      ...AUTH_OPTIONS,
      method: 'POST',
      body,
      signal: options.signal,
    });
  },

  updateCartItem(
    itemId: string,
    body: CartItemUpdateInput,
    options: ConsumerRequestOptions = {},
  ): Promise<CartItem> {
    return apiData<CartItem>(`/api/mall/cart/items/${encodeURIComponent(itemId)}`, {
      ...AUTH_OPTIONS,
      method: 'PATCH',
      body,
      signal: options.signal,
    });
  },

  removeCartItem(
    itemId: string,
    options: ConsumerRequestOptions = {},
  ): Promise<OperationAccepted> {
    return apiData<OperationAccepted>(`/api/mall/cart/items/${encodeURIComponent(itemId)}`, {
      ...AUTH_OPTIONS,
      method: 'DELETE',
      signal: options.signal,
    });
  },

  listAddresses(
    query?: AddressListQuery,
    options: ConsumerRequestOptions = {},
  ): Promise<PageData<Address>> {
    return apiData<PageData<Address>>(pageQuery('/api/mall/addresses', query), {
      ...AUTH_OPTIONS,
      signal: options.signal,
    });
  },

  createAddress(body: AddressInput, options: ConsumerRequestOptions = {}): Promise<Address> {
    return apiData<Address>('/api/mall/addresses', {
      ...AUTH_OPTIONS,
      method: 'POST',
      body,
      signal: options.signal,
    });
  },

  updateAddress(
    id: string,
    body: Partial<AddressInput>,
    options: ConsumerRequestOptions = {},
  ): Promise<Address> {
    return apiData<Address>(`/api/mall/addresses/${encodeURIComponent(id)}`, {
      ...AUTH_OPTIONS,
      method: 'PATCH',
      body,
      signal: options.signal,
    });
  },

  deleteAddress(id: string, options: ConsumerRequestOptions = {}): Promise<OperationAccepted> {
    return apiData<OperationAccepted>(`/api/mall/addresses/${encodeURIComponent(id)}`, {
      ...AUTH_OPTIONS,
      method: 'DELETE',
      signal: options.signal,
    });
  },

  setDefaultAddress(id: string, options: ConsumerRequestOptions = {}): Promise<Address> {
    return apiData<Address>(
      `/api/mall/addresses/${encodeURIComponent(id)}/default`,
      {
        ...AUTH_OPTIONS,
        method: 'POST',
        signal: options.signal,
      },
    );
  },

  previewCheckout(
    body: CheckoutPayload,
    options: ConsumerRequestOptions = {},
  ): Promise<CheckoutPreview> {
    return apiData<CheckoutPreview>('/api/mall/checkout/preview', {
      ...AUTH_OPTIONS,
      method: 'POST',
      body,
      signal: options.signal,
    });
  },

  createOrder(
    body: CheckoutPayload,
    idempotencyKey: string,
    options: ConsumerRequestOptions = {},
  ): Promise<Order> {
    return apiData<Order>('/api/mall/orders', {
      ...AUTH_OPTIONS,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  listOrders(
    query: OrderListQuery = {},
    options: ConsumerRequestOptions = {},
  ): Promise<PageData<Order>> {
    return apiData<PageData<Order>>(buildOrderListQuery(query), {
      ...AUTH_OPTIONS,
      signal: options.signal,
    });
  },

  getOrder(id: string, options: ConsumerRequestOptions = {}): Promise<Order> {
    return apiData<Order>(`/api/mall/orders/${encodeURIComponent(id)}`, {
      ...AUTH_OPTIONS,
      signal: options.signal,
    });
  },

  cancelOrder(
    id: string,
    body: { reason?: string },
    idempotencyKey: string,
    options: ConsumerRequestOptions = {},
  ): Promise<Order> {
    return apiData<Order>(`/api/mall/orders/${encodeURIComponent(id)}/cancel`, {
      ...AUTH_OPTIONS,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },

  updateOrderAddress(
    id: string,
    addressId: string,
    options: ConsumerRequestOptions = {},
  ): Promise<Order> {
    return apiData<Order>(`/api/mall/orders/${encodeURIComponent(id)}/address`, {
      ...AUTH_OPTIONS,
      method: 'PATCH',
      body: { address_id: addressId },
      signal: options.signal,
    });
  },
};
