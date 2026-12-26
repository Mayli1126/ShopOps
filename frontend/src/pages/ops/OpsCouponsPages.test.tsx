import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { CouponDetail } from '@/api/marketing';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsCouponsPage } from './OpsCouponsPage';
import { OpsCouponDetailPage } from './OpsCouponDetailPage';

vi.mock('@/api/marketing', () => ({
  opsMarketingApi: {
    listFlashSales: vi.fn(),
    createFlashSale: vi.fn(),
    getFlashSale: vi.fn(),
    updateFlashSale: vi.fn(),
    pauseFlashSale: vi.fn(),
    resumeFlashSale: vi.fn(),
    endFlashSale: vi.fn(),
    listCoupons: vi.fn(),
    createCoupon: vi.fn(),
    getCoupon: vi.fn(),
    updateCoupon: vi.fn(),
    pauseCoupon: vi.fn(),
    resumeCoupon: vi.fn(),
    endCoupon: vi.fn(),
  },
  mallMarketingApi: {},
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: { createProposal: vi.fn() },
}));

import { opsMarketingApi } from '@/api/marketing';
import { opsActionsApi } from '@/api/opsActions';

const marketingMock = vi.mocked(opsMarketingApi);
const actionsMock = vi.mocked(opsActionsApi);

const PRODUCT_ID = '22222222-2222-7222-8222-222222222222';

const couponDraft: CouponDetail = {
  id: 'coupon-1',
  store_id: 'store-1',
  name: '满100减20',
  coupon_type: 'AMOUNT_OFF',
  threshold_cents: 10000,
  discount_amount_cents: 2000,
  scope_type: 'ALL_STORE_PRODUCTS',
  total_quantity: 100,
  claimed_quantity: 20,
  per_user_limit: 2,
  claim_start_at: '2027-01-01T00:00:00Z',
  claim_end_at: '2027-01-05T00:00:00Z',
  use_start_at: '2027-01-01T00:00:00Z',
  use_end_at: '2027-02-01T00:00:00Z',
  status: 'DRAFT',
  approval_id: null,
  version: 2,
};

const couponRejected: CouponDetail = {
  ...couponDraft,
  status: 'REJECTED',
};

const couponActive: CouponDetail = {
  ...couponDraft,
  status: 'ACTIVE',
  version: 3,
  claimed_quantity: 50,
  stats: { used_quantity: 12, discount_total_cents: 24000 },
  used_quantity: 12,
  locked_quantity: 3,
};

const couponPaused: CouponDetail = {
  ...couponDraft,
  status: 'PAUSED',
  version: 3,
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

function renderAt(entry: string) {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route
          path="/ops/coupons"
          element={
            <>
              <OpsCouponsPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/ops/coupons/:id" element={<OpsCouponDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ops coupon pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    marketingMock.listCoupons.mockResolvedValue({
      items: [couponActive, { ...couponDraft, id: 'coupon-2', name: '草稿券' }],
      total: 2,
      page: 1,
      page_size: 20,
    });
    marketingMock.createCoupon.mockResolvedValue(couponDraft);
    marketingMock.getCoupon.mockResolvedValue(couponDraft);
    marketingMock.updateCoupon.mockResolvedValue(couponDraft);
    marketingMock.pauseCoupon.mockResolvedValue(couponPaused);
    marketingMock.resumeCoupon.mockResolvedValue(couponActive);
    marketingMock.endCoupon.mockResolvedValue({ ...couponActive, status: 'ENDED' });
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-coupon-proposal',
      status: 'PENDING',
      approval_mode: 'APPROVAL',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders coupon list with URL filters and role/platform restrictions', async () => {
    renderAt('/ops/coupons?status=ACTIVE&page=2&sort=created_at');
    expect(await screen.findByTestId('ops-coupon-card-coupon-1')).toBeInTheDocument();
    expect(marketingMock.listCoupons).toHaveBeenCalledWith(
      { status: 'ACTIVE', page: 2, page_size: 20, sort: 'created_at' },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      '/ops/coupons?status=ACTIVE&page=2&sort=created_at',
    );
    const card = screen.getByTestId('ops-coupon-card-coupon-1');
    expect(card).toHaveTextContent('可领取');
    expect(card).toHaveTextContent('满减券');
    expect(card).toHaveTextContent('满 ¥100.00 可用');
    expect(card).toHaveTextContent('减 ¥20.00');
    expect(card).toHaveTextContent('发行总量：100');
    expect(card).toHaveTextContent('已领取：50');
    expect(card).toHaveTextContent('剩余可领：50');
    expect(card).toHaveTextContent('每人限领：2');
    expect(screen.getByTestId('view-ops-coupon-coupon-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/coupons/coupon-1',
    );
    expect(screen.getByTestId('create-coupon')).toBeInTheDocument();
    cleanup();

    setActor('CS');
    renderAt('/ops/coupons');
    await screen.findByTestId('ops-coupon-card-coupon-1');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('create-coupon')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    marketingMock.listCoupons.mockClear();
    renderAt('/ops/coupons');
    expect(await screen.findByText('平台管理员不进入优惠券管理')).toBeInTheDocument();
    expect(marketingMock.listCoupons).not.toHaveBeenCalled();
  });

  it('validates type/scope/window linkage and creates PERCENT_OFF coupon with key retry', async () => {
    marketingMock.listCoupons.mockResolvedValue({
      items: [],
      total: 0,
      page: 1,
      page_size: 20,
    });
    marketingMock.createCoupon
      .mockRejectedValueOnce(new ApiError({ code: 'VALIDATION_ERROR', httpStatus: 400 }))
      .mockResolvedValueOnce(couponDraft);
    renderAt('/ops/coupons');
    await screen.findByText('暂无优惠券');
    fireEvent.click(screen.getByTestId('create-coupon'));
    expect(await screen.findByTestId('coupon-form-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    expect(await screen.findByTestId('coupon-form-validation-error')).toHaveTextContent(
      '请输入优惠券名称',
    );
    fireEvent.change(screen.getByTestId('coupon-name'), { target: { value: '  新券  ' } });

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '券类型' }));
    fireEvent.click(await screen.findByText('折扣券'));
    expect(screen.queryByTestId('coupon-discount-amount')).not.toBeInTheDocument();
    expect(screen.getByTestId('coupon-discount-rate')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('coupon-threshold'), { target: { value: '100' } });
    fireEvent.change(screen.getByTestId('coupon-discount-rate'), { target: { value: '10001' } });
    fireEvent.change(screen.getByTestId('coupon-max-discount'), { target: { value: '50' } });
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    expect(await screen.findByTestId('coupon-form-validation-error')).toHaveTextContent(
      '0-10000',
    );

    fireEvent.mouseDown(screen.getByRole('combobox', { name: '适用范围' }));
    fireEvent.click(await screen.findByText('指定商品'));
    fireEvent.change(screen.getByTestId('coupon-scope-ids'), {
      target: { value: 'not-a-uuid' },
    });
    fireEvent.change(screen.getByTestId('coupon-discount-rate'), { target: { value: '9000' } });
    fireEvent.change(screen.getByTestId('coupon-total-quantity'), { target: { value: '100' } });
    fireEvent.change(screen.getByTestId('coupon-per-user-limit'), { target: { value: '1' } });
    fireEvent.change(screen.getByTestId('coupon-claim-start'), {
      target: { value: '2027-01-01T00:00:00Z' },
    });
    fireEvent.change(screen.getByTestId('coupon-claim-end'), {
      target: { value: '2027-01-05T00:00:00Z' },
    });
    fireEvent.change(screen.getByTestId('coupon-use-start'), {
      target: { value: '2027-01-02T00:00:00Z' },
    });
    fireEvent.change(screen.getByTestId('coupon-use-end'), {
      target: { value: '2027-01-01T00:00:00Z' },
    });
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    expect(await screen.findByTestId('coupon-form-validation-error')).toHaveTextContent(
      '商品 ID 必须是合法的 UUID',
    );
    fireEvent.change(screen.getByTestId('coupon-scope-ids'), {
      target: { value: PRODUCT_ID },
    });
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    expect(await screen.findByTestId('coupon-form-validation-error')).toHaveTextContent(
      '使用开始时间必须早于结束时间',
    );
    fireEvent.change(screen.getByTestId('coupon-use-end'), {
      target: { value: '2027-02-01T00:00:00Z' },
    });
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    await waitFor(() => expect(marketingMock.createCoupon).toHaveBeenCalledTimes(1));
    const [body, key] = marketingMock.createCoupon.mock.calls[0];
    expect(body).toEqual({
      name: '新券',
      coupon_type: 'PERCENT_OFF',
      threshold_cents: 10000,
      discount_rate_bps: 9000,
      max_discount_cents: 5000,
      scope_type: 'PRODUCT_LIST',
      scope_ids_json: [PRODUCT_ID],
      total_quantity: 100,
      per_user_limit: 1,
      claim_start_at: '2027-01-01T00:00:00Z',
      claim_end_at: '2027-01-05T00:00:00Z',
      use_start_at: '2027-01-02T00:00:00Z',
      use_end_at: '2027-02-01T00:00:00Z',
    });
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(key?.[14]).toBe('7');
    expect(await screen.findByTestId('coupon-form-error')).toHaveTextContent('请求参数');
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    await waitFor(() => expect(marketingMock.createCoupon).toHaveBeenCalledTimes(2));
    expect(marketingMock.createCoupon.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(marketingMock.listCoupons).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('ops-coupons-notice')).toHaveTextContent(
      '优惠券草稿已创建',
    );
    expect(screen.queryByTestId('coupon-form-modal')).not.toBeInTheDocument();
  });

  it('renders coupon detail/stats and enforces role/status restrictions', async () => {
    marketingMock.getCoupon.mockResolvedValueOnce(couponActive);
    const first = renderAt('/ops/coupons/coupon-1');
    expect(await screen.findByTestId('ops-coupon-detail')).toBeInTheDocument();
    expect(screen.getByTestId('ops-coupon-detail-status')).toHaveTextContent('可领取');
    expect(screen.getByTestId('ops-coupon-detail')).toHaveTextContent('满减券');
    expect(screen.getByTestId('ops-coupon-detail')).toHaveTextContent('满 ¥100.00 可用');
    expect(screen.getByTestId('ops-coupon-detail')).toHaveTextContent('剩余可领：50');
    expect(screen.getByTestId('coupon-stats-card')).toHaveTextContent('已核销：12');
    expect(screen.getByTestId('coupon-stats-card')).toHaveTextContent('已锁定：3');
    expect(screen.getByTestId('coupon-stats-json')).toHaveTextContent('discount_total_cents');
    expect(screen.getByTestId('coupon-increase-quantity')).toBeInTheDocument();
    expect(screen.getByTestId('coupon-pause')).toBeInTheDocument();
    expect(screen.getByTestId('coupon-end')).toBeInTheDocument();
    expect(screen.queryByTestId('coupon-edit')).not.toBeInTheDocument();
    expect(screen.queryByTestId('coupon-publish')).not.toBeInTheDocument();
    expect(screen.queryByTestId('coupon-resume')).not.toBeInTheDocument();
    first.unmount();

    marketingMock.getCoupon.mockResolvedValueOnce(couponDraft);
    const second = renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('ops-coupon-detail');
    expect(screen.getByTestId('coupon-edit')).toBeInTheDocument();
    expect(screen.getByTestId('coupon-publish')).toBeInTheDocument();
    expect(screen.queryByTestId('coupon-increase-quantity')).not.toBeInTheDocument();
    second.unmount();

    marketingMock.getCoupon.mockResolvedValueOnce(couponRejected);
    const third = renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('ops-coupon-detail');
    expect(screen.getByTestId('coupon-rejected-hint')).toHaveTextContent('回到 DRAFT');
    expect(screen.getByTestId('coupon-edit')).toBeInTheDocument();
    expect(screen.queryByTestId('coupon-publish')).not.toBeInTheDocument();
    third.unmount();

    setActor('CS');
    marketingMock.getCoupon.mockResolvedValueOnce(couponDraft);
    const fourth = renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('ops-coupon-detail');
    expect(screen.getByText('只读')).toBeInTheDocument();
    expect(screen.queryByTestId('coupon-edit')).not.toBeInTheDocument();
    expect(screen.queryByTestId('coupon-publish')).not.toBeInTheDocument();
    fourth.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    marketingMock.getCoupon.mockClear();
    renderAt('/ops/coupons/coupon-1');
    expect(await screen.findByText('平台管理员不进入优惠券管理')).toBeInTheDocument();
    expect(marketingMock.getCoupon).not.toHaveBeenCalled();
  });

  it('edits REJECTED coupon with expected_version and publishes via actions with key retry', async () => {
    marketingMock.getCoupon
      .mockResolvedValueOnce(couponRejected)
      .mockResolvedValueOnce(couponDraft)
      .mockResolvedValueOnce(couponDraft);
    actionsMock.createProposal
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({
        approval_id: 'approval-coupon-pub',
        status: 'PENDING',
        approval_mode: 'APPROVAL',
      });
    renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('coupon-edit');
    fireEvent.click(screen.getByTestId('coupon-edit'));
    expect(await screen.findByTestId('coupon-form-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('coupon-name'), { target: { value: '修改后优惠券' } });
    fireEvent.click(screen.getByTestId('coupon-form-submit'));
    await waitFor(() => expect(marketingMock.updateCoupon).toHaveBeenCalledTimes(1));
    const [updateId, updateBody, updateKey] = marketingMock.updateCoupon.mock.calls[0];
    expect(updateId).toBe('coupon-1');
    expect(updateBody).toEqual({
      name: '修改后优惠券',
      threshold_cents: 10000,
      discount_amount_cents: 2000,
      total_quantity: 100,
      per_user_limit: 2,
      claim_start_at: couponRejected.claim_start_at,
      claim_end_at: couponRejected.claim_end_at,
      use_start_at: couponRejected.use_start_at,
      use_end_at: couponRejected.use_end_at,
      expected_version: 2,
    });
    expect(updateKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getCoupon).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('coupon-detail-notice')).toHaveTextContent(
      '已保存并回到 DRAFT',
    );
    expect(screen.queryByTestId('coupon-form-modal')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('coupon-publish'));
    fireEvent.click(screen.getByTestId('coupon-publish'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [proposalBody, proposalKey] = actionsMock.createProposal.mock.calls[0];
    expect(proposalBody).toMatchObject({
      action_type: 'PUBLISH_COUPON',
      approval_mode: 'APPROVAL',
      params: { coupon_id: 'coupon-1' },
    });
    expect(proposalKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('coupon-publish-error')).toHaveTextContent('当前业务状态');
    fireEvent.click(screen.getByTestId('coupon-publish'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(2));
    expect(actionsMock.createProposal.mock.calls[1][1]).toBe(proposalKey);
    await waitFor(() => expect(marketingMock.getCoupon).toHaveBeenCalledTimes(3));
    const notice = await screen.findByTestId('coupon-detail-notice');
    expect(notice).toHaveTextContent('已提交优惠券发布审批提案');
    expect(screen.getByTestId('coupon-proposal-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-coupon-pub',
    );
  });

  it('submits increase-quantity proposal and runs direct pause/resume/end endpoints with keys', async () => {
    marketingMock.getCoupon.mockResolvedValue(couponActive);
    const first = renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('coupon-increase-quantity');
    fireEvent.click(screen.getByTestId('coupon-increase-quantity'));
    expect(await screen.findByTestId('coupon-increase-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('coupon-increase-submit'));
    expect(await screen.findByTestId('coupon-increase-validation-error')).toHaveTextContent(
      '正整数',
    );
    fireEvent.change(screen.getByTestId('coupon-increase-delta'), { target: { value: '50' } });
    fireEvent.click(screen.getByTestId('coupon-increase-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [increaseBody, increaseKey] = actionsMock.createProposal.mock.calls[0];
    expect(increaseBody).toMatchObject({
      action_type: 'INCREASE_COUPON_QUANTITY',
      approval_mode: 'APPROVAL',
      params: { coupon_id: 'coupon-1', delta: 50 },
    });
    expect(increaseKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getCoupon).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('coupon-detail-notice')).toHaveTextContent(
      '已提交增发发行量审批提案',
    );
    expect(screen.getByTestId('coupon-proposal-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-coupon-proposal',
    );

    // pause with same-key retry
    marketingMock.pauseCoupon
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce(couponPaused);
    fireEvent.click(await screen.findByTestId('coupon-pause'));
    fireEvent.click(screen.getByTestId('coupon-pause'));
    await waitFor(() => expect(marketingMock.pauseCoupon).toHaveBeenCalledTimes(1));
    const [pauseId, pauseKey] = marketingMock.pauseCoupon.mock.calls[0];
    expect(pauseId).toBe('coupon-1');
    expect(pauseKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('coupon-pause-error')).toHaveTextContent('当前业务状态');
    fireEvent.click(screen.getByTestId('coupon-pause'));
    await waitFor(() => expect(marketingMock.pauseCoupon).toHaveBeenCalledTimes(2));
    expect(marketingMock.pauseCoupon.mock.calls[1][1]).toBe(pauseKey);
    await waitFor(() => expect(marketingMock.getCoupon).toHaveBeenCalledTimes(3));
    expect(await screen.findByTestId('coupon-detail-notice')).toHaveTextContent(
      '已暂停优惠券',
    );

    // end
    fireEvent.click(await screen.findByTestId('coupon-end'));
    await waitFor(() => expect(marketingMock.endCoupon).toHaveBeenCalledTimes(1));
    expect(marketingMock.endCoupon.mock.calls[0][0]).toBe('coupon-1');
    expect(marketingMock.endCoupon.mock.calls[0][1]).toMatch(/^[0-9a-f-]{36}$/);
    first.unmount();

    // resume on PAUSED
    marketingMock.getCoupon.mockClear();
    marketingMock.getCoupon
      .mockResolvedValueOnce(couponPaused)
      .mockResolvedValueOnce(couponPaused);
    renderAt('/ops/coupons/coupon-1');
    await screen.findByTestId('coupon-resume');
    fireEvent.click(screen.getByTestId('coupon-resume'));
    await waitFor(() => expect(marketingMock.resumeCoupon).toHaveBeenCalledTimes(1));
    expect(marketingMock.resumeCoupon.mock.calls[0][0]).toBe('coupon-1');
    expect(marketingMock.resumeCoupon.mock.calls[0][1]).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(marketingMock.getCoupon).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('coupon-detail-notice')).toHaveTextContent(
      '已恢复优惠券',
    );
  });

  it('shows not-found, forbidden and retryable error states on coupon detail', async () => {
    marketingMock.getCoupon.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = renderAt('/ops/coupons/missing');
    expect(await screen.findByText('优惠券不存在')).toBeInTheDocument();
    first.unmount();

    marketingMock.getCoupon.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderAt('/ops/coupons/coupon-1');
    expect(await screen.findByText('无权查看该优惠券')).toBeInTheDocument();
    cleanup();

    marketingMock.getCoupon
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue(couponDraft);
    renderAt('/ops/coupons/coupon-1');
    expect(await screen.findByText('优惠券详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-coupon-detail')).toBeInTheDocument();
  });
});
