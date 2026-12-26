import { useCallback, useMemo, useRef, useState } from 'react';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { opsAnomaliesApi, type AnomalyScanInput } from '@/api/anomalies';
import { errorMessage, isApiError } from '@/api/errors';
import type { AnomalyPriority, AnomalyTicketStatus, AnomalyType } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { severityColor, severityLabel } from './opsProductUtils';
import {
  ANOMALY_PRIORITIES,
  ANOMALY_PRIORITY_LABELS,
  ANOMALY_SCOPE_OPTIONS,
  ANOMALY_SORT_OPTIONS,
  ANOMALY_TICKET_STATUSES,
  ANOMALY_TICKET_STATUS_LABELS,
  ANOMALY_TYPES,
  ANOMALY_TYPE_LABELS,
  anomalyPriorityColor,
  anomalyPriorityLabel,
  anomalyTicketStatusColor,
  anomalyTicketStatusLabel,
  anomalyTypeLabel,
  buildAnomaliesParams,
  canScanAnomalies,
  parseAnomaliesParams,
  type AnomaliesUrlState,
} from './anomalyUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...ANOMALY_TICKET_STATUSES.map((status) => ({
    value: status,
    label: ANOMALY_TICKET_STATUS_LABELS[status],
  })),
];
const TYPE_OPTIONS = [
  { value: '', label: '全部异常类型' },
  ...ANOMALY_TYPES.map((type) => ({ value: type, label: ANOMALY_TYPE_LABELS[type] })),
];
const RISK_OPTIONS = [
  { value: '', label: '全部风险等级' },
  { value: 'LOW', label: '低风险 LOW' },
  { value: 'MEDIUM', label: '中风险 MEDIUM' },
  { value: 'HIGH', label: '高风险 HIGH' },
];
const PRIORITY_OPTIONS = [
  { value: '', label: '全部优先级' },
  ...ANOMALY_PRIORITIES.map((priority) => ({
    value: priority,
    label: ANOMALY_PRIORITY_LABELS[priority],
  })),
];

export function OpsAnomaliesPage() {
  usePageTitle('订单异常 - ShopOps 运营端', '查看异常工单、触发异常扫描并查看证据摘要。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canScan = canScanAnomalies(storeRole, user?.platform_role);

  const [scanScope, setScanScope] = useState<'' | 'ORDER' | 'PRODUCT' | 'STORE'>('');
  const [notice, setNotice] = useState<string | null>(null);
  const [scanError, setScanError] = useState<unknown>(null);
  const scanCaughtRef = useRef<unknown>(null);

  const state = useMemo(
    () => parseAnomaliesParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-anomalies:${selectedStoreId ?? ''}:${state.status}:${state.anomalyType}:${state.riskLevel}:${state.priority}:${state.from}:${state.to}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsAnomaliesApi.list(
        {
          status: state.status || undefined,
          anomaly_type: state.anomalyType || undefined,
          risk_level: state.riskLevel || undefined,
          priority: state.priority || undefined,
          from: state.from || undefined,
          to: state.to || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<AnomaliesUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: AnomaliesUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildAnomaliesParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  const scanAction = useIdempotentAction(
    `ops:anomalies:scan:${scanScope}`,
    async (key) => {
      try {
        const body: AnomalyScanInput = scanScope ? { scope: scanScope } : {};
        return await opsAnomaliesApi.scan(body, key);
      } catch (caught) {
        scanCaughtRef.current = caught;
        throw caught;
      }
    },
  );

  const runScan = async () => {
    if (scanAction.pending) return;
    scanCaughtRef.current = null;
    const result = await scanAction.run();
    if (result) {
      setScanError(null);
      setNotice(
        `异常扫描请求已提交（${result.status || 'ACCEPTED'}，ID：${result.id || '—'}），已刷新异常工单列表。`,
      );
      resource.retry();
    } else if (scanCaughtRef.current) {
      setScanError(scanCaughtRef.current);
    }
  };

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入异常管理"
        description="订单异常属于店铺业务页面，平台管理员不能进入店铺异常操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载异常工单…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看异常工单"
          description="当前账号没有访问该店铺异常工单的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="异常工单加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const tickets = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(
    state.status || state.anomalyType || state.riskLevel || state.priority || state.from || state.to,
  );

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-anomalies-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>订单异常</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的异常工单；STORE_ADMIN/OPS 可扫描、接单、保存计划与转人工/关闭；CS 仅可执行异常动作；APPROVER 可转人工/关闭，所有店铺角色可只读查看。
          </Typography.Paragraph>
        </div>
        {canScan ? (
          <Space wrap data-testid="anomaly-scan-controls">
            <Select
              aria-label="扫描范围"
              data-testid="anomaly-scan-scope"
              value={scanScope}
              options={[...ANOMALY_SCOPE_OPTIONS]}
              disabled={scanAction.pending}
              onChange={(value: '' | 'ORDER' | 'PRODUCT' | 'STORE') => setScanScope(value)}
              style={{ minWidth: 150 }}
            />
            <Button
              type="primary"
              loading={scanAction.pending}
              disabled={scanAction.pending}
              data-testid="anomaly-scan-button"
              onClick={() => void runScan()}
            >
              触发异常扫描
            </Button>
          </Space>
        ) : null}
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="anomaly-scan-notice" />
      ) : null}
      {scanError ? (
        <Alert
          type="error"
          showIcon
          message="触发异常扫描失败"
          description={errorMessage(scanError)}
          data-testid="anomaly-scan-error"
        />
      ) : null}

      <Space wrap data-testid="ops-anomaly-filters">
        <Select
          aria-label="筛选异常状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: AnomalyTicketStatus | '') => update({ status })}
          style={{ minWidth: 140 }}
        />
        <Select
          aria-label="筛选异常类型"
          value={state.anomalyType || ''}
          options={TYPE_OPTIONS}
          onChange={(anomalyType: AnomalyType | '') => update({ anomalyType })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="筛选风险等级"
          value={state.riskLevel || ''}
          options={RISK_OPTIONS}
          onChange={(riskLevel: AnomaliesUrlState['riskLevel']) => update({ riskLevel })}
          style={{ minWidth: 130 }}
        />
        <Select
          aria-label="筛选优先级"
          value={state.priority || ''}
          options={PRIORITY_OPTIONS}
          onChange={(priority: AnomalyPriority | '') => update({ priority })}
          style={{ minWidth: 130 }}
        />
        <Input
          key={`from-${state.from}`}
          aria-label="发现时间起"
          data-testid="anomaly-filter-from"
          placeholder="from（ISO，可选）"
          defaultValue={state.from}
          style={{ width: 180 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.from) update({ from: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.from) update({ from: value });
          }}
        />
        <Input
          key={`to-${state.to}`}
          aria-label="发现时间止"
          data-testid="anomaly-filter-to"
          placeholder="to（ISO，可选）"
          defaultValue={state.to}
          style={{ width: 180 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.to) update({ to: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.to) update({ to: value });
          }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...ANOMALY_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 130 }}
        />
        <Button
          onClick={resetFilters}
          disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {tickets.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无异常工单"
          description={hasFilters ? '当前筛选条件下没有异常工单。' : '当前店铺暂无异常工单。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {tickets.map((ticket) => (
            <Card key={ticket.id} size="small" data-testid={`anomaly-card-${ticket.id}`}>
              <div
                style={{
                  display: 'flex',
                  justifyContent: 'space-between',
                  gap: 16,
                  flexWrap: 'wrap',
                }}
              >
                <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 260 }}>
                  <Space wrap>
                    <Tag
                      color={anomalyTicketStatusColor(ticket.status)}
                      data-testid={`anomaly-status-${ticket.id}`}
                    >
                      {anomalyTicketStatusLabel(ticket.status)}
                    </Tag>
                    <Tag>{anomalyTypeLabel(ticket.anomaly_type)}</Tag>
                    <Tag color={severityColor(ticket.risk_level)}>
                      风险：{severityLabel(ticket.risk_level)} / {ticket.risk_level}
                    </Tag>
                    <Tag color={anomalyPriorityColor(ticket.priority)}>
                      {anomalyPriorityLabel(ticket.priority)}
                    </Tag>
                    <Typography.Text strong>异常单号：{ticket.id}</Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text>
                      范围：{ticket.scope_type} / {ticket.scope_id}
                    </Typography.Text>
                    {ticket.order_id ? (
                      <Typography.Text>关联订单：{ticket.order_id}</Typography.Text>
                    ) : null}
                    {ticket.version != null ? (
                      <Typography.Text type="secondary">版本：v{ticket.version}</Typography.Text>
                    ) : null}
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">
                      首次发现：{formatDateTime(ticket.first_detected_at)}
                    </Typography.Text>
                    <Typography.Text type="secondary">
                      最近发现：{formatDateTime(ticket.last_detected_at)}
                    </Typography.Text>
                  </Space>
                </Space>
                <Space wrap align="start">
                  <Link to={`/ops/anomalies/${ticket.id}`}>
                    <Button type="primary" data-testid={`view-anomaly-${ticket.id}`}>
                      查看详情
                    </Button>
                  </Link>
                </Space>
              </div>
            </Card>
          ))}
        </Space>
      )}

      {total > 0 ? (
        <div style={{ display: 'flex', justifyContent: 'center' }}>
          <Pagination
            current={state.page}
            pageSize={state.pageSize}
            total={total}
            showSizeChanger={false}
            showTotal={(count) => `共 ${count} 条异常工单`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}
