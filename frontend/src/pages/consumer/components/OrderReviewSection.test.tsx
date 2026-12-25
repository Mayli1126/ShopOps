import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { Order } from '@/api/types';
import { OrderReviewSection } from './OrderReviewSection';

vi.mock('@/api/logistics', () => ({
  logisticsApi: {
    createReview: vi.fn(),
  },
}));

import { logisticsApi } from '@/api/logistics';

const logisticsMock = vi.mocked(logisticsApi);

const baseOrder: Order = {
  id: 'order-1',
  order_source: 'NORMAL',
  status: 'COMPLETED',
  payable_cents: 100,
  items: [
    {
      id: 'item-1',
      sku_id: 'sku-1',
      title_snapshot: '商品一',
      spec_snapshot_json: { 颜色: '黑' },
      quantity: 1,
      line_amount_cents: 100,
      paid_amount_cents: 100,
    },
    {
      id: 'item-2',
      sku_id: 'sku-2',
      title_snapshot: '商品二',
      spec_snapshot_json: { 颜色: '白' },
      quantity: 1,
      line_amount_cents: 100,
      paid_amount_cents: 100,
    },
  ],
  reviews: [
    {
      id: 'review-1',
      order_item_id: 'item-1',
      rating: 4,
      content: '已评价内容',
      status: 'PUBLISHED',
      images_json: ['javascript:alert(1)', 'https://example.com/a.png'],
      created_at: '2026-12-25T12:00:00',
    },
  ],
};

describe('OrderReviewSection', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    logisticsMock.createReview.mockResolvedValue({
      id: 'review-2',
      order_item_id: 'item-2',
      rating: 5,
    });
  });

  afterEach(() => cleanup());

  it('hides review submission until order is COMPLETED', () => {
    render(<OrderReviewSection order={{ ...baseOrder, status: 'SHIPPED', reviews: [] }} onChanged={vi.fn()} />);
    expect(screen.getByText(/订单完成后可评价商品/)).toBeInTheDocument();
    expect(screen.queryByTestId('open-review-item-2')).not.toBeInTheDocument();
  });

  it('renders existing reviews, safe images only and disables already-reviewed items', () => {
    render(<OrderReviewSection order={baseOrder} onChanged={vi.fn()} />);
    expect(screen.getByTestId('review-review-1')).toHaveTextContent('已评价内容');
    expect(screen.getByTestId('review-review-1')).toHaveTextContent('评分：4 星');
    expect(screen.getByText('无效图片地址')).toBeInTheDocument();
    expect(document.body.textContent).not.toContain('javascript:alert(1)');
    expect(screen.getByRole('img', { name: '评价图片 2' })).toHaveAttribute(
      'src',
      'https://example.com/a.png',
    );
    expect(screen.queryByTestId('open-review-item-1')).not.toBeInTheDocument();
    expect(screen.getByTestId('open-review-item-2')).toBeInTheDocument();
  });

  it('validates review form, submits with UUIDv7 key and refreshes order', async () => {
    const onChanged = vi.fn();
    render(<OrderReviewSection order={baseOrder} onChanged={onChanged} />);
    fireEvent.click(screen.getByTestId('open-review-item-2'));
    expect(await screen.findByTestId('review-modal')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('review-submit'));
    expect(await screen.findByTestId('review-validation-error')).toHaveTextContent('请选择 1-5 星评分');
    expect(logisticsMock.createReview).not.toHaveBeenCalled();

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '评分' }));
    fireEvent.click(await screen.findByText('5 星'));
    fireEvent.change(screen.getByTestId('review-content'), { target: { value: '  很好用  ' } });
    fireEvent.change(screen.getByTestId('review-images'), {
      target: { value: 'javascript:alert(1)' },
    });
    fireEvent.click(screen.getByTestId('review-submit'));
    expect(await screen.findByTestId('review-validation-error')).toHaveTextContent('图片地址仅支持');

    fireEvent.change(screen.getByTestId('review-images'), {
      target: { value: '/seed/placeholders/digital_phone.svg' },
    });
    fireEvent.click(screen.getByTestId('review-submit'));
    fireEvent.click(screen.getByTestId('review-submit'));
    await waitFor(() => expect(logisticsMock.createReview).toHaveBeenCalledTimes(1));
    const [orderId, body, key] = logisticsMock.createReview.mock.calls[0];
    expect(orderId).toBe('order-1');
    expect(body).toEqual({
      order_item_id: 'item-2',
      rating: 5,
      content: '很好用',
      images: ['/seed/placeholders/digital_phone.svg'],
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key[14]).toBe('7');
    await waitFor(() => expect(onChanged).toHaveBeenCalledTimes(1));
  });

  it('shows duplicate review STATE_CONFLICT error and allows retry with same key', async () => {
    logisticsMock.createReview
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ id: 'review-2', order_item_id: 'item-2', rating: 5 });
    render(<OrderReviewSection order={baseOrder} onChanged={vi.fn()} />);
    fireEvent.click(screen.getByTestId('open-review-item-2'));
    fireEvent.mouseDown(screen.getByRole('combobox', { name: '评分' }));
    fireEvent.click(await screen.findByText('5 星'));
    fireEvent.click(screen.getByTestId('review-submit'));
    expect(await screen.findByTestId('review-submit-error')).toHaveTextContent('当前业务状态不允许');
    fireEvent.click(screen.getByTestId('review-submit'));
    await waitFor(() => expect(logisticsMock.createReview).toHaveBeenCalledTimes(2));
    expect(logisticsMock.createReview.mock.calls[0][2]).toBe(
      logisticsMock.createReview.mock.calls[1][2],
    );
  });
});
