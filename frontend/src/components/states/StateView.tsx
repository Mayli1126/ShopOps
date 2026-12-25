import type { ReactNode } from 'react';
import { Alert, Button, Empty, Result, Skeleton, Space, Spin, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import type { ApiError } from '@/api/errors';
import type { StateKind } from '@/types';

export interface StateViewProps {
  kind: StateKind;
  title?: string;
  description?: string;
  error?: ApiError | Error | null;
  onRetry?: () => void;
  retrying?: boolean;
  action?: ReactNode;
  traceId?: string;
  className?: string;
}

const DEFAULT_TITLES: Record<StateKind, string> = {
  loading: '加载中',
  empty: '暂无数据',
  error: '加载失败',
  forbidden: '无权限访问',
  'not-found': '页面不存在',
  disabled: '当前不可用',
  'out-of-stock': '库存不足',
  'sold-out-limit': '已售罄或超过限购',
  'payment-pending': '支付处理中',
  'approval-waiting': '等待审批或确认',
  executing: '执行中',
  'execution-failed': '执行失败',
  'manual-takeover': '需要人工接管',
};

const DEFAULT_DESCRIPTIONS: Record<StateKind, string> = {
  loading: '正在获取最新数据，请稍候。',
  empty: '当前没有可展示的内容。',
  error: '请求未成功，请稍后重试。',
  forbidden: '当前账号没有访问该页面或执行该操作的权限。',
  'not-found': '请求的内容不存在或对当前账号不可见。',
  disabled: '当前对象已禁用或下架，暂不可操作。',
  'out-of-stock': '当前库存不足，请调整数量或稍后再试。',
  'sold-out-limit': '活动已售罄或已达到购买上限。',
  'payment-pending': '支付结果确认中，请勿重复支付，稍后刷新状态。',
  'approval-waiting': '等待审批或确认结果，页面不会自动替你批准。',
  executing: '操作正在执行，请勿重复提交。',
  'execution-failed': '执行未成功，请查看错误信息后重试或转人工处理。',
  'manual-takeover': '当前任务需要人工接管，请在人工处理入口继续。',
};

function errorText(error?: ApiError | Error | null): string | null {
  if (!error) return null;
  if ('userMessage' in error && typeof error.userMessage === 'string') return error.userMessage;
  return error.message || null;
}

export function StateView({
  kind,
  title,
  description,
  error,
  onRetry,
  retrying = false,
  action,
  traceId,
  className,
}: StateViewProps) {
  const resolvedTitle = title ?? DEFAULT_TITLES[kind];
  const message = errorText(error);
  const resolvedDescription = description ?? message ?? DEFAULT_DESCRIPTIONS[kind];

  if (kind === 'loading') {
    return (
      <div className={className} data-state={kind} role="status" aria-live="polite">
        <Space direction="vertical" align="center" size="middle" style={{ width: '100%', padding: 32 }}>
          <Spin />
          <Typography.Text type="secondary">{resolvedDescription}</Typography.Text>
          <Skeleton active paragraph={{ rows: 2 }} title={false} />
        </Space>
      </div>
    );
  }

  if (kind === 'empty') {
    return (
      <div className={className} data-state={kind}>
        <Empty
          description={
            title ? (
              <Space direction="vertical" size={4}>
                <Typography.Text strong>{resolvedTitle}</Typography.Text>
                <Typography.Text type="secondary">{resolvedDescription}</Typography.Text>
              </Space>
            ) : (
              resolvedDescription
            )
          }
        >
          {action}
        </Empty>
      </div>
    );
  }

  const statusMap: Partial<Record<StateKind, '403' | '404' | '500' | 'error' | 'warning' | 'info'>> = {
    error: 'error',
    forbidden: '403',
    'not-found': '404',
    disabled: 'warning',
    'out-of-stock': 'warning',
    'sold-out-limit': 'warning',
    'payment-pending': 'info',
    'approval-waiting': 'warning',
    executing: 'info',
    'execution-failed': 'error',
    'manual-takeover': 'warning',
  };

  const code = error && 'code' in error ? (error as ApiError).code : undefined;
  const resolvedTraceId = traceId ?? (error && 'traceId' in error ? (error as ApiError).traceId : undefined);

  return (
    <div className={className} data-state={kind} data-testid="state-view">
      <Result
        status={statusMap[kind] ?? 'info'}
        title={resolvedTitle}
        subTitle={resolvedDescription}
        extra={
          <Space direction="vertical" size="small" align="center">
            <Space wrap>
              {onRetry ? (
                <Button
                  type="primary"
                  icon={<ReloadOutlined />}
                  onClick={onRetry}
                  loading={retrying}
                  disabled={retrying || kind === 'executing'}
                >
                  重试
                </Button>
              ) : null}
              {action}
            </Space>
            {kind === 'executing' ? <Spin size="small" /> : null}
            {code || resolvedTraceId ? (
              <Typography.Text type="secondary" data-testid="state-error-meta">
                {code ? `错误码：${code}` : ''}
                {code && resolvedTraceId ? ' · ' : ''}
                {resolvedTraceId ? `Trace：${resolvedTraceId}` : ''}
              </Typography.Text>
            ) : null}
          </Space>
        }
      />
      {kind === 'execution-failed' && error ? (
        <Alert
          type="error"
          showIcon
          message="执行失败"
          description="未执行成功的动作不会自动重试；请核对状态后手动重试或转人工。"
          style={{ maxWidth: 560, margin: '0 auto 24px' }}
        />
      ) : null}
    </div>
  );
}
