import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { AnomalyTicket } from '@/api/types';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import type { StoreRole } from '@/types';
import { OpsAnomaliesPage } from './OpsAnomaliesPage';
import { OpsAnomalyDetailPage } from './OpsAnomalyDetailPage';

vi.mock('@/api/anomalies', () => ({
  opsAnomaliesApi: {
    list: vi.fn(),
    get: vi.fn(),
    scan: vi.fn(),
    ack: vi.fn(),
    manualTakeover: vi.fn(),
    close: vi.fn(),
    savePlan: vi.fn(),
    executeAction: vi.fn(),
  },
}));

vi.mock('@/api/opsActions', () => ({
  opsActionsApi: { createProposal: vi.fn() },
}));

import { opsAnomaliesApi } from '@/api/anomalies';
import { opsActionsApi } from '@/api/opsActions';

const anomaliesMock = vi.mocked(opsAnomaliesApi);
const actionsMock = vi.mocked(opsActionsApi);

const ORDER_ID = '11111111-1111-7111-8111-111111111111';

const baseTicket: AnomalyTicket = {
  id: 'anomaly-1',
  store_id: 'store-1',
  anomaly_type: 'LATE_SHIPMENT',
  scope_type: 'ORDER',
  scope_id: ORDER_ID,
  order_id: ORDER_ID,
  risk_level: 'HIGH',
  priority: 'P1',
  status: 'OPEN',
  evidence_json: {
    reason: '超过承诺发货时间',
    phone: '13800138000',
    token: 'secret-token-value',
  },
  plan_json: null,
  first_detected_at: '2026-12-26T10:00:00',
  last_detected_at: '2026-12-26T10:30:00',
  version: 2,
  actions: [
    {
      id: 'action-1',
      ticket_id: 'anomaly-1',
      action_type: 'EXPEDITE_WAREHOUSE',
      params_json: { reason: '已催仓' } as unknown as Record<string, never>,
      status: 'EXECUTED',
      approval_id: null,
      result_json: { ok: true },
      executed_at: '2026-12-26T10:10:00',
    },
    {
      id: 'action-2',
      ticket_id: 'anomaly-1',
      action_type: 'MARK_ORDER_RISK',
      params_json: {},
      status: 'WAITING',
      approval_id: 'approval-act-2',
      result_json: null,
      executed_at: null,
    },
  ],
};

const executedAction = {
  id: 'action-new',
  ticket_id: 'anomaly-1',
  store_id: 'store-1',
  action_type: 'EXPEDITE_WAREHOUSE' as const,
  params_json: {},
  status: 'EXECUTED' as const,
  approval_id: null,
  result_json: { notified: true },
  executed_at: '2026-12-26T11:00:00',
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
          path="/ops/anomalies"
          element={
            <>
              <OpsAnomaliesPage />
              <LocationProbe />
            </>
          }
        />
        <Route path="/ops/anomalies/:id" element={<OpsAnomalyDetailPage />} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('ops anomaly pages', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    setActor('STORE_ADMIN');
    anomaliesMock.list.mockResolvedValue({
      items: [baseTicket],
      total: 1,
      page: 1,
      page_size: 20,
    });
    anomaliesMock.get.mockResolvedValue(baseTicket);
    anomaliesMock.scan.mockResolvedValue({ id: 'scan-1', status: 'ACCEPTED' });
    anomaliesMock.ack.mockResolvedValue({ ...baseTicket, status: 'ANALYZING' });
    anomaliesMock.manualTakeover.mockResolvedValue({ ...baseTicket, status: 'MANUAL' });
    anomaliesMock.close.mockResolvedValue({ ...baseTicket, status: 'CLOSED' });
    anomaliesMock.savePlan.mockResolvedValue({
      ...baseTicket,
      plan_json: { steps: ['催仓'] },
    });
    anomaliesMock.executeAction.mockResolvedValue(executedAction);
    actionsMock.createProposal.mockResolvedValue({
      approval_id: 'approval-proposal',
      status: 'PENDING',
      approval_mode: 'CONFIRMATION',
    });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('renders anomaly list with URL filters and triggers scan with same-key retry', async () => {
    anomaliesMock.scan
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ id: 'scan-1', status: 'ACCEPTED' });
    renderAt(
      '/ops/anomalies?status=OPEN&anomaly_type=LATE_SHIPMENT&risk_level=HIGH&priority=P1&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );
    expect(await screen.findByTestId('anomaly-card-anomaly-1')).toBeInTheDocument();
    expect(anomaliesMock.list).toHaveBeenCalledWith(
      {
        status: 'OPEN',
        anomaly_type: 'LATE_SHIPMENT',
        risk_level: 'HIGH',
        priority: 'P1',
        from: '2026-12-01',
        to: '2026-12-31',
        page: 2,
        page_size: 20,
        sort: 'created_at',
      },
      expect.anything(),
    );
    expect(screen.getByTestId('location')).toHaveTextContent(
      'status=OPEN&anomaly_type=LATE_SHIPMENT&risk_level=HIGH&priority=P1&from=2026-12-01&to=2026-12-31&page=2&sort=created_at',
    );
    const card = screen.getByTestId('anomaly-card-anomaly-1');
    expect(card).toHaveTextContent('待处理');
    expect(card).toHaveTextContent('延迟发货');
    expect(card).toHaveTextContent('风险：高 / HIGH');
    expect(card).toHaveTextContent('P1 紧急');
    expect(card).toHaveTextContent('关联订单：11111111-1111-7111-8111-111111111111');
    expect(screen.getByTestId('view-anomaly-anomaly-1').closest('a')).toHaveAttribute(
      'href',
      '/ops/anomalies/anomaly-1',
    );
    expect(screen.getByTestId('anomaly-scan-button')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('anomaly-scan-button'));
    fireEvent.click(screen.getByTestId('anomaly-scan-button'));
    await waitFor(() => expect(anomaliesMock.scan).toHaveBeenCalledTimes(1));
    const [scanBody, scanKey] = anomaliesMock.scan.mock.calls[0];
    expect(scanBody).toEqual({});
    expect(scanKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(scanKey?.[14]).toBe('7');
    expect(await screen.findByTestId('anomaly-scan-error')).toHaveTextContent('当前业务状态');
    expect(anomaliesMock.list).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('anomaly-scan-button'));
    await waitFor(() => expect(anomaliesMock.scan).toHaveBeenCalledTimes(2));
    expect(anomaliesMock.scan.mock.calls[1][1]).toBe(scanKey);
    await waitFor(() => expect(anomaliesMock.list).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('anomaly-scan-notice')).toHaveTextContent('已刷新异常工单列表');
  });

  it('hides scan for CS/APPROVER and blocks platform admin on list', async () => {
    setActor('CS');
    const first = renderAt('/ops/anomalies');
    await screen.findByTestId('anomaly-card-anomaly-1');
    expect(screen.queryByTestId('anomaly-scan-button')).not.toBeInTheDocument();
    first.unmount();

    setActor('APPROVER');
    renderAt('/ops/anomalies');
    await screen.findByTestId('anomaly-card-anomaly-1');
    expect(screen.queryByTestId('anomaly-scan-button')).not.toBeInTheDocument();
    cleanup();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    anomaliesMock.list.mockClear();
    renderAt('/ops/anomalies');
    expect(await screen.findByText('平台管理员不进入异常管理')).toBeInTheDocument();
    expect(anomaliesMock.list).not.toHaveBeenCalled();
  });

  it('renders detail evidence/plan/actions and enforces D26 role matrix', async () => {
    const first = renderAt('/ops/anomalies/anomaly-1');
    expect(await screen.findByTestId('ops-anomaly-detail')).toBeInTheDocument();
    expect(screen.getByTestId('anomaly-detail-status')).toHaveTextContent('待处理');
    expect(screen.getByTestId('anomaly-order-link')).toHaveAttribute(
      'href',
      `/ops/orders/${ORDER_ID}`,
    );
    const evidence = screen.getByTestId('anomaly-evidence-json');
    expect(evidence).toHaveTextContent('超过承诺发货时间');
    expect(evidence).toHaveTextContent('138****8000');
    expect(evidence).toHaveTextContent('[已脱敏]');
    expect(evidence.textContent).not.toContain('13800138000');
    expect(evidence.textContent).not.toContain('secret-token-value');
    expect(screen.getByTestId('anomaly-plan-card')).toHaveTextContent('尚未保存异常计划');
    expect(screen.getByTestId('anomaly-action-record-action-1')).toHaveTextContent('已执行');
    expect(screen.getByTestId('anomaly-action-approval-action-2')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-act-2',
    );
    expect(screen.getByTestId('anomaly-ack-button')).toBeInTheDocument();
    expect(screen.getByTestId('open-anomaly-plan')).toBeInTheDocument();
    expect(screen.getByTestId('open-manual-takeover')).toBeInTheDocument();
    expect(screen.getByTestId('open-anomaly-close')).toBeInTheDocument();
    expect(screen.getByTestId('open-anomaly-proposal')).toBeInTheDocument();
    expect(screen.getByTestId('anomaly-action-EXPEDITE_WAREHOUSE')).toBeInTheDocument();
    first.unmount();

    setActor('CS');
    const second = renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('ops-anomaly-detail');
    expect(screen.queryByTestId('anomaly-ack-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-anomaly-plan')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-manual-takeover')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-anomaly-close')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-anomaly-proposal')).not.toBeInTheDocument();
    expect(screen.getByTestId('anomaly-action-EXPEDITE_WAREHOUSE')).toBeInTheDocument();
    expect(screen.getByTestId('anomaly-action-CONTACT_CUSTOMER')).toBeInTheDocument();
    expect(screen.getByTestId('anomaly-action-MARK_ORDER_RISK')).toBeInTheDocument();
    second.unmount();

    setActor('APPROVER');
    const third = renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('ops-anomaly-detail');
    expect(screen.queryByTestId('anomaly-ack-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-anomaly-plan')).not.toBeInTheDocument();
    expect(screen.queryByTestId('open-anomaly-proposal')).not.toBeInTheDocument();
    expect(screen.queryByTestId('anomaly-action-EXPEDITE_WAREHOUSE')).not.toBeInTheDocument();
    expect(screen.getByTestId('open-manual-takeover')).toBeInTheDocument();
    expect(screen.getByTestId('open-anomaly-close')).toBeInTheDocument();
    third.unmount();

    setActor('STORE_ADMIN', 'PLATFORM_ADMIN');
    anomaliesMock.get.mockClear();
    renderAt('/ops/anomalies/anomaly-1');
    expect(await screen.findByText('平台管理员不进入异常管理')).toBeInTheDocument();
    expect(anomaliesMock.get).not.toHaveBeenCalled();
  });

  it('acks anomaly with same-key retry and refreshes authoritative status', async () => {
    anomaliesMock.get
      .mockResolvedValueOnce(baseTicket)
      .mockResolvedValueOnce({ ...baseTicket, status: 'ANALYZING' });
    anomaliesMock.ack
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...baseTicket, status: 'ANALYZING' });
    renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('anomaly-ack-button');
    fireEvent.click(screen.getByTestId('anomaly-ack-button'));
    fireEvent.click(screen.getByTestId('anomaly-ack-button'));
    await waitFor(() => expect(anomaliesMock.ack).toHaveBeenCalledTimes(1));
    const [ticketId, key] = anomaliesMock.ack.mock.calls[0];
    expect(ticketId).toBe('anomaly-1');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('anomaly-ack-error')).toHaveTextContent('当前业务状态');
    expect(anomaliesMock.get).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('anomaly-ack-button'));
    await waitFor(() => expect(anomaliesMock.ack).toHaveBeenCalledTimes(2));
    expect(anomaliesMock.ack.mock.calls[1][1]).toBe(key);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(screen.getByTestId('anomaly-detail-status')).toHaveTextContent('分析中'),
    );
    expect(screen.getByTestId('anomaly-detail-notice')).toHaveTextContent('异常已接单');
    expect(screen.queryByTestId('anomaly-ack-button')).not.toBeInTheDocument();
  });

  it('validates and submits manual-takeover, plan and close actions with refresh', async () => {
    anomaliesMock.manualTakeover
      .mockRejectedValueOnce(new ApiError({ code: 'STATE_CONFLICT', httpStatus: 409 }))
      .mockResolvedValueOnce({ ...baseTicket, status: 'MANUAL' });
    renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('open-manual-takeover');

    fireEvent.click(screen.getByTestId('open-manual-takeover'));
    expect(await screen.findByTestId('anomaly-reason-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    expect(await screen.findByTestId('anomaly-reason-validation-error')).toHaveTextContent(
      '请填写原因',
    );
    fireEvent.change(screen.getByTestId('anomaly-reason-input'), {
      target: { value: 'x'.repeat(513) },
    });
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    expect(await screen.findByTestId('anomaly-reason-validation-error')).toHaveTextContent(
      '不能超过 512 个字符',
    );
    fireEvent.change(screen.getByTestId('anomaly-reason-input'), {
      target: { value: '  需人工处理  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    await waitFor(() => expect(anomaliesMock.manualTakeover).toHaveBeenCalledTimes(1));
    const [takeoverId, takeoverBody, takeoverKey] = anomaliesMock.manualTakeover.mock.calls[0];
    expect(takeoverId).toBe('anomaly-1');
    expect(takeoverBody).toEqual({ reason: '需人工处理' });
    expect(takeoverKey).toMatch(/^[0-9a-f-]{36}$/);
    expect(await screen.findByTestId('anomaly-reason-error')).toHaveTextContent('当前业务状态');
    expect(anomaliesMock.get).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    await waitFor(() => expect(anomaliesMock.manualTakeover).toHaveBeenCalledTimes(2));
    expect(anomaliesMock.manualTakeover.mock.calls[1][2]).toBe(takeoverKey);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('anomaly-detail-notice')).toHaveTextContent('已转人工处理');
    expect(screen.queryByTestId('anomaly-reason-modal')).not.toBeInTheDocument();
    await screen.findByTestId('open-anomaly-plan');

    // plan save (only saves, never executes)
    fireEvent.click(screen.getByTestId('open-anomaly-plan'));
    expect(await screen.findByTestId('anomaly-plan-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('anomaly-plan-submit'));
    expect(await screen.findByTestId('anomaly-plan-validation-error')).toHaveTextContent(
      '请输入计划 JSON 对象',
    );
    fireEvent.change(screen.getByTestId('anomaly-plan-input'), { target: { value: '[]' } });
    fireEvent.click(screen.getByTestId('anomaly-plan-submit'));
    expect(await screen.findByTestId('anomaly-plan-validation-error')).toHaveTextContent(
      'JSON 对象',
    );
    fireEvent.change(screen.getByTestId('anomaly-plan-input'), {
      target: { value: '{"steps":["催仓"]}' },
    });
    fireEvent.click(screen.getByTestId('anomaly-plan-submit'));
    await waitFor(() => expect(anomaliesMock.savePlan).toHaveBeenCalledTimes(1));
    const [planId, planBody, planKey] = anomaliesMock.savePlan.mock.calls[0];
    expect(planId).toBe('anomaly-1');
    expect(planBody).toEqual({ plan_json: { steps: ['催仓'] } });
    expect(planKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(3));
    expect(await screen.findByTestId('anomaly-detail-notice')).toHaveTextContent(
      '异常计划已保存（仅保存不执行）',
    );
    expect(screen.queryByTestId('anomaly-plan-modal')).not.toBeInTheDocument();
    await screen.findByTestId('open-anomaly-close');

    // close with required reason
    fireEvent.click(screen.getByTestId('open-anomaly-close'));
    expect(await screen.findByTestId('anomaly-reason-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    expect(await screen.findByTestId('anomaly-reason-validation-error')).toHaveTextContent(
      '请填写原因',
    );
    fireEvent.change(screen.getByTestId('anomaly-reason-input'), {
      target: { value: '  已处理完成  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-reason-submit'));
    await waitFor(() => expect(anomaliesMock.close).toHaveBeenCalledTimes(1));
    const [closeId, closeBody, closeKey] = anomaliesMock.close.mock.calls[0];
    expect(closeId).toBe('anomaly-1');
    expect(closeBody).toEqual({ reason: '已处理完成' });
    expect(closeKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(4));
    expect(await screen.findByTestId('anomaly-detail-notice')).toHaveTextContent(
      '异常工单已关闭（CLOSED）',
    );
  });

  it('executes direct anomaly actions for CS and creates confirmation proposals via actions API', async () => {
    setActor('CS');
    anomaliesMock.executeAction
      .mockResolvedValueOnce(executedAction)
      .mockResolvedValueOnce({
        ...executedAction,
        id: 'action-contact',
        action_type: 'CONTACT_CUSTOMER',
      })
      .mockResolvedValueOnce({
        ...executedAction,
        id: 'action-risk',
        action_type: 'MARK_ORDER_RISK',
      });
    const first = renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('anomaly-action-EXPEDITE_WAREHOUSE');

    fireEvent.click(screen.getByTestId('anomaly-action-EXPEDITE_WAREHOUSE'));
    expect(await screen.findByTestId('anomaly-action-modal')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    expect(await screen.findByTestId('anomaly-action-validation-error')).toHaveTextContent(
      '请填写催仓原因',
    );
    fireEvent.change(screen.getByTestId('anomaly-action-reason'), {
      target: { value: '  尽快发货  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    await waitFor(() => expect(anomaliesMock.executeAction).toHaveBeenCalledTimes(1));
    const [actionTicketId, actionBody, actionKey] = anomaliesMock.executeAction.mock.calls[0];
    expect(actionTicketId).toBe('anomaly-1');
    expect(actionBody).toEqual({
      action_type: 'EXPEDITE_WAREHOUSE',
      params: { order_id: ORDER_ID, anomaly_id: 'anomaly-1', reason: '尽快发货' },
    });
    expect(actionKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(2));
    expect(await screen.findByTestId('anomaly-detail-notice')).toHaveTextContent(
      '已执行异常动作 催仓',
    );

    // contact customer
    fireEvent.click(await screen.findByTestId('anomaly-action-CONTACT_CUSTOMER'));
    expect(await screen.findByTestId('anomaly-action-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('anomaly-action-content'), {
      target: { value: '  请联系客服  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    await waitFor(() => expect(anomaliesMock.executeAction).toHaveBeenCalledTimes(2));
    expect(anomaliesMock.executeAction.mock.calls[1][1]).toEqual({
      action_type: 'CONTACT_CUSTOMER',
      params: {
        order_id: ORDER_ID,
        anomaly_id: 'anomaly-1',
        channel: 'IN_APP',
        content: '请联系客服',
      },
    });
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(3));

    // mark order risk
    fireEvent.click(await screen.findByTestId('anomaly-action-MARK_ORDER_RISK'));
    expect(await screen.findByTestId('anomaly-action-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('anomaly-action-reason'), {
      target: { value: '  疑似诈骗  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    await waitFor(() => expect(anomaliesMock.executeAction).toHaveBeenCalledTimes(3));
    expect(anomaliesMock.executeAction.mock.calls[2][1]).toEqual({
      action_type: 'MARK_ORDER_RISK',
      params: { order_id: ORDER_ID, risk_level: 'MEDIUM', reason: '疑似诈骗' },
    });
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(4));
    expect(screen.queryByTestId('open-anomaly-proposal')).not.toBeInTheDocument();
    first.unmount();

    // store admin proposal goes through /api/ops/actions and shows approval link
    setActor('STORE_ADMIN');
    anomaliesMock.get.mockClear();
    const second = renderAt('/ops/anomalies/anomaly-1');
    await screen.findByTestId('open-anomaly-proposal');
    fireEvent.click(screen.getByTestId('open-anomaly-proposal'));
    expect(await screen.findByTestId('anomaly-action-modal')).toBeInTheDocument();
    fireEvent.change(screen.getByTestId('anomaly-action-reason'), {
      target: { value: '  催仓提案  ' },
    });
    fireEvent.click(screen.getByTestId('anomaly-action-submit'));
    await waitFor(() => expect(actionsMock.createProposal).toHaveBeenCalledTimes(1));
    const [proposalBody, proposalKey] = actionsMock.createProposal.mock.calls[0];
    expect(proposalBody).toMatchObject({
      action_type: 'EXPEDITE_WAREHOUSE',
      approval_mode: 'CONFIRMATION',
      params: { order_id: ORDER_ID, anomaly_id: 'anomaly-1', reason: '催仓提案' },
    });
    expect(proposalKey).toMatch(/^[0-9a-f-]{36}$/);
    await waitFor(() => expect(anomaliesMock.get).toHaveBeenCalledTimes(2));
    const notice = await screen.findByTestId('anomaly-detail-notice');
    expect(notice).toHaveTextContent('已创建异常动作确认提案');
    expect(screen.getByTestId('anomaly-proposal-approval-link')).toHaveAttribute(
      'href',
      '/ops/approvals/approval-proposal',
    );
    expect(screen.queryByTestId('anomaly-action-modal')).not.toBeInTheDocument();
    second.unmount();
  });

  it('shows not-found, forbidden and retryable error states on detail', async () => {
    anomaliesMock.get.mockRejectedValueOnce(
      new ApiError({ code: 'NOT_FOUND', httpStatus: 404 }),
    );
    const first = renderAt('/ops/anomalies/missing');
    expect(await screen.findByText('异常工单不存在')).toBeInTheDocument();
    first.unmount();

    anomaliesMock.get.mockRejectedValueOnce(
      new ApiError({ code: 'FORBIDDEN', httpStatus: 403 }),
    );
    renderAt('/ops/anomalies/anomaly-1');
    expect(await screen.findByText('无权查看该异常工单')).toBeInTheDocument();
    cleanup();

    anomaliesMock.get
      .mockRejectedValueOnce(new Error('network down'))
      .mockResolvedValue(baseTicket);
    renderAt('/ops/anomalies/anomaly-1');
    expect(await screen.findByText('异常工单详情加载失败')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }));
    expect(await screen.findByTestId('ops-anomaly-detail')).toBeInTheDocument();
  });
});
