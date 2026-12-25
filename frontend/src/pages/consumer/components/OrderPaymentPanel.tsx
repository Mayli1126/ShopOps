import { useEffect, useRef, useState } from 'react';
import { Alert, Button, Space, Tag, Typography } from 'antd';
import { errorMessage, isApiError } from '@/api/errors';
import { paymentsApi } from '@/api/payments';
import type { MockPaymentOutcome, Order } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import {
  formatDateTime,
  formatPriceCents,
  getMockPaymentOutcomes,
  getPaymentUiState,
  latestPaymentSummary,
  mockPaymentOutcomeLabel,
  orderStatusLabel,
  paymentStatusColor,
  paymentStatusLabel,
} from '../consumerUtils';

export interface OrderPaymentPanelProps {
  order: Order;
  onChanged: () => void | Promise<void>;
  compact?: boolean;
}

const REFRESH_ON_ERROR_CODES = new Set([
  'PAYMENT_TIMEOUT',
  'ORDER_NOT_PAYABLE',
  'PAYMENT_NOT_ALLOWED',
]);

export function OrderPaymentPanel({ order, onChanged, compact = false }: OrderPaymentPanelProps) {
  const currentUser = useAuthStore((state) => state.user);
  const [notice, setNotice] = useState<string | null>(null);
  const lastHandledErrorRef = useRef<unknown>(null);

  const summary = latestPaymentSummary(order);
  const now = Date.now();
  const uiState = getPaymentUiState(order, summary, now);
  const mockOutcomes = getMockPaymentOutcomes(order, summary, now);
  const isOwner =
    !order.user_id || !currentUser?.id || order.user_id === currentUser.id;

  const payAction = useIdempotentAction(`order:pay:${order.id}`, (key) =>
    paymentsApi.payOrder(order.id, key),
  );
  const mockSuccessAction = useIdempotentAction(
    `order:mock:${order.id}:${summary?.id ?? 'none'}:${summary?.attempt_no ?? 0}:SUCCESS`,
    (key) => paymentsApi.triggerMockCallback(order.id, 'SUCCESS', key),
  );
  const mockFailedAction = useIdempotentAction(
    `order:mock:${order.id}:${summary?.id ?? 'none'}:${summary?.attempt_no ?? 0}:FAILED`,
    (key) => paymentsApi.triggerMockCallback(order.id, 'FAILED', key),
  );
  const mockPending = mockSuccessAction.pending || mockFailedAction.pending;
  const anyPending = payAction.pending || mockPending;
  const mockError = mockSuccessAction.error ?? mockFailedAction.error;

  const refreshOrder = async () => {
    try {
      await onChanged();
    } catch {
      // The parent refresh is best-effort; the payment action result is unchanged.
    }
  };

  useEffect(() => {
    const error = payAction.error;
    if (
      error &&
      error !== lastHandledErrorRef.current &&
      isApiError(error) &&
      REFRESH_ON_ERROR_CODES.has(error.code)
    ) {
      lastHandledErrorRef.current = error;
      void refreshOrder();
    }
    // refreshOrder is intentionally read from the current render for this one-shot refresh.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [payAction.error]);

  const handlePay = async () => {
    if (anyPending) return;
    setNotice(null);
    const result = await payAction.run();
    if (result) {
      setNotice(
        `支付请求已受理（支付状态：${paymentStatusLabel(result.status)}，尝试次数：${result.attempt_no}），已刷新订单状态。`,
      );
      await refreshOrder();
    }
  };

  const handleMock = async (outcome: MockPaymentOutcome) => {
    if (anyPending) return;
    setNotice(null);
    const action = outcome === 'SUCCESS' ? mockSuccessAction : mockFailedAction;
    const result = await action.run();
    if (result) {
      const prefix = result.outcome === 'PAYMENT_EXCEPTION' ? '模拟支付回调返回异常' : '模拟支付回调已处理';
      setNotice(
        `${prefix}（支付状态：${paymentStatusLabel(result.payment_status)}，订单状态：${orderStatusLabel(result.order_status)}），已刷新订单。`,
      );
      await refreshOrder();
    }
  };

  return (
    <Space
      direction="vertical"
      size={compact ? 'small' : 'middle'}
      style={{ width: '100%' }}
      data-testid={`order-payment-panel-${order.id}`}
    >
      <Space wrap>
        <Typography.Text strong>支付状态：</Typography.Text>
        {summary ? (
          <Tag color={paymentStatusColor(summary.status)} data-testid="payment-status-tag">
            {paymentStatusLabel(summary.status)}
          </Tag>
        ) : (
          <Tag data-testid="payment-status-tag">尚未发起支付</Tag>
        )}
        {summary ? (
          <Typography.Text data-testid="payment-amount">
            支付金额：{formatPriceCents(summary.amount_cents)}
          </Typography.Text>
        ) : (
          <Typography.Text data-testid="payment-amount">
            应付金额：{formatPriceCents(order.payable_cents)}
          </Typography.Text>
        )}
        <Typography.Text data-testid="payment-attempt">
          尝试次数：{summary ? summary.attempt_no : '—'}
        </Typography.Text>
        <Typography.Text data-testid="payment-deadline">
          支付截止：{formatDateTime(order.payment_deadline_at)}
        </Typography.Text>
        {summary?.channel ? (
          <Typography.Text data-testid="payment-channel">支付渠道：{summary.channel}</Typography.Text>
        ) : null}
        {summary?.paid_at ? (
          <Typography.Text data-testid="payment-paid-at">
            支付时间：{formatDateTime(summary.paid_at)}
          </Typography.Text>
        ) : null}
      </Space>

      {notice ? (
        <Alert type="info" showIcon message={notice} data-testid="payment-notice" />
      ) : null}

      {payAction.error ? (
        <Alert
          type="error"
          showIcon
          data-testid="pay-order-error"
          message="支付操作失败"
          description={errorMessage(payAction.error)}
          action={
            <Button size="small" onClick={() => void refreshOrder()}>
              刷新订单
            </Button>
          }
        />
      ) : null}

      {mockError ? (
        <Alert
          type="error"
          showIcon
          data-testid="mock-pay-error"
          message="模拟支付操作失败"
          description={errorMessage(mockError)}
          action={
            <Button size="small" onClick={() => void refreshOrder()}>
              刷新订单
            </Button>
          }
        />
      ) : null}

      {!isOwner ? (
        <Alert type="warning" showIcon message="仅订单本人可以发起支付或模拟支付" />
      ) : null}

      {isOwner && uiState === 'expired' ? (
        <Alert
          type="warning"
          showIcon
          data-testid="payment-expired"
          message="支付已超时"
          description="订单已超过支付截止时间，请刷新订单查看后端最终状态；超时/取消后不能恢复支付。"
          action={
            <Button size="small" onClick={() => void refreshOrder()}>
              刷新订单
            </Button>
          }
        />
      ) : null}

      {isOwner && uiState === 'awaiting_refresh' ? (
        <Alert
          type="warning"
          showIcon
          data-testid="payment-awaiting-refresh"
          message="支付状态待刷新"
          description="后端记录支付成功但订单仍待支付，请刷新订单确认最新状态，本页不会重复发起支付。"
          action={
            <Button size="small" onClick={() => void refreshOrder()}>
              刷新订单
            </Button>
          }
        />
      ) : null}

      {isOwner && uiState === 'cancelled' ? (
        <Alert
          type="info"
          showIcon
          data-testid="payment-cancelled"
          message="支付已取消，不能恢复支付"
        />
      ) : null}

      {isOwner && (uiState === 'pay' || uiState === 'repay') ? (
        <Space wrap>
          <Button
            type="primary"
            loading={payAction.pending}
            disabled={anyPending}
            data-testid="pay-order-button"
            onClick={() => void handlePay()}
          >
            {uiState === 'repay' ? '重新支付' : '去支付'}
          </Button>
          <Typography.Text type="secondary">
            {uiState === 'repay'
              ? '上次支付未成功，当前仍在支付截止时间内，可重新发起支付。'
              : '仅发起支付请求，支付结果以支付回调后的订单状态为准。'}
          </Typography.Text>
        </Space>
      ) : null}

      {isOwner && uiState === 'pending_payment' ? (
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          {mockOutcomes.length > 0 ? (
            <Alert
              type="info"
              showIcon
              message="模拟支付（dev/test）"
              description="后端返回的 Mock 支付信息可用；点击后将由后端走真实签名/幂等/校验回调链路，并刷新订单状态。"
            />
          ) : (
            <Alert
              type="info"
              showIcon
              message="支付处理中"
              description="等待支付结果回调，本页不会重复发起支付。"
            />
          )}
          {mockOutcomes.length > 0 ? (
            <Space wrap>
              {mockOutcomes.map((outcome) => {
                const action = outcome === 'SUCCESS' ? mockSuccessAction : mockFailedAction;
                return (
                  <Button
                    key={outcome}
                    type={outcome === 'SUCCESS' ? 'primary' : 'default'}
                    danger={outcome === 'FAILED'}
                    loading={action.pending}
                    disabled={anyPending}
                    data-testid={`mock-pay-${outcome.toLowerCase()}`}
                    onClick={() => void handleMock(outcome)}
                  >
                    {mockPaymentOutcomeLabel(outcome)}
                  </Button>
                );
              })}
            </Space>
          ) : null}
        </Space>
      ) : null}

    </Space>
  );
}
