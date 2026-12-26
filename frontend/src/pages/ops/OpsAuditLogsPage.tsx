import { useCallback, useMemo } from 'react';
import { Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { auditApi } from '@/api/audit';
import { errorMessage, isApiError } from '@/api/errors';
import { isPlatformAdmin } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import {
  AUDIT_SORT_OPTIONS,
  buildAuditLogsParams,
  parseAuditLogsParams,
  type AuditLogsUrlState,
} from './auditUtils';

const FILTER_FIELDS: Array<{
  field: keyof Pick<
    AuditLogsUrlState,
    'bizType' | 'bizId' | 'action' | 'actorType' | 'actorId' | 'traceId' | 'from' | 'to'
  >;
  label: string;
  testId: string;
  placeholder: string;
}> = [
  { field: 'bizType', label: '业务类型', testId: 'audit-filter-biz-type', placeholder: 'biz_type' },
  { field: 'bizId', label: '业务 ID', testId: 'audit-filter-biz-id', placeholder: 'biz_id（UUID）' },
  { field: 'action', label: '动作', testId: 'audit-filter-action', placeholder: 'action' },
  { field: 'actorType', label: '操作者类型', testId: 'audit-filter-actor-type', placeholder: 'actor_type' },
  { field: 'actorId', label: '操作者 ID', testId: 'audit-filter-actor-id', placeholder: 'actor_id（UUID）' },
  { field: 'traceId', label: 'Trace ID', testId: 'audit-filter-trace-id', placeholder: 'trace_id' },
  { field: 'from', label: '开始时间', testId: 'audit-filter-from', placeholder: 'from（ISO）' },
  { field: 'to', label: '结束时间', testId: 'audit-filter-to', placeholder: 'to（ISO）' },
];

export function OpsAuditLogsPage() {
  usePageTitle('审计日志 - ShopOps 运营端', '只读查询本店审计日志并脱敏展示关键快照。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const state = useMemo(
    () => parseAuditLogsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-audit-logs:${selectedStoreId ?? ''}:${state.bizType}:${state.bizId}:${state.action}:${state.actorType}:${state.actorId}:${state.traceId}:${state.from}:${state.to}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      auditApi.list(
        {
          biz_type: state.bizType || undefined,
          biz_id: state.bizId || undefined,
          action: state.action || undefined,
          actor_type: state.actorType || undefined,
          actor_id: state.actorId || undefined,
          trace_id: state.traceId || undefined,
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
    (patch: Partial<AuditLogsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: AuditLogsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildAuditLogsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入审计查询"
        description="审计查询属于店铺业务页面，平台管理员不能进入店铺审计操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载审计日志…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看审计日志"
          description="当前账号没有访问该店铺审计日志的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="审计日志加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const logs = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(
    state.bizType ||
      state.bizId ||
      state.action ||
      state.actorType ||
      state.actorId ||
      state.traceId ||
      state.from ||
      state.to,
  );

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-audit-logs-page">
      <div>
        <Space wrap>
          <Typography.Title level={2}>审计日志</Typography.Title>
          <Tag>只读</Tag>
        </Space>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
          仅展示当前选中店铺的审计记录；before/after 快照在展示前再次脱敏，不展示密钥、Token、完整 PII 或堆栈。
        </Typography.Paragraph>
      </div>

      <Space wrap data-testid="audit-filters">
        {FILTER_FIELDS.map((item) => (
          <Input
            key={`${item.field}-${String(state[item.field])}`}
            aria-label={item.label}
            data-testid={item.testId}
            placeholder={item.placeholder}
            defaultValue={state[item.field]}
            style={{ width: 180 }}
            onBlur={(event) => {
              const value = event.target.value.trim();
              if (value !== state[item.field]) {
                update({ [item.field]: value } as Partial<AuditLogsUrlState>);
              }
            }}
            onPressEnter={(event) => {
              const value = (event.target as HTMLInputElement).value.trim();
              if (value !== state[item.field]) {
                update({ [item.field]: value } as Partial<AuditLogsUrlState>);
              }
            }}
          />
        ))}
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...AUDIT_SORT_OPTIONS]}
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

      {logs.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无审计日志"
          description={hasFilters ? '当前筛选条件下没有审计日志。' : '当前店铺暂无审计日志。'}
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
          {logs.map((log) => (
            <Card key={log.id} size="small" data-testid={`audit-log-card-${log.id}`}>
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                <Space wrap>
                  <Tag color="blue">{log.actor_type}</Tag>
                  <Tag>{log.source}</Tag>
                  <Tag color="purple">{log.biz_type}</Tag>
                  <Typography.Text strong>{log.action}</Typography.Text>
                  {log.created_at ? (
                    <Typography.Text type="secondary">
                      {formatDateTime(log.created_at)}
                    </Typography.Text>
                  ) : null}
                </Space>
                <Space wrap size="middle">
                  <Typography.Text>日志 ID：{log.id}</Typography.Text>
                  {log.actor_id ? (
                    <Typography.Text>操作者 ID：{log.actor_id}</Typography.Text>
                  ) : null}
                  <Typography.Text>业务 ID：{log.biz_id}</Typography.Text>
                  {log.trace_id ? (
                    <Typography.Text type="secondary">Trace ID：{log.trace_id}</Typography.Text>
                  ) : null}
                  {log.approval_id ? (
                    <Link
                      to={`/ops/approvals/${log.approval_id}`}
                      data-testid={`audit-approval-link-${log.id}`}
                    >
                      查看审批
                    </Link>
                  ) : null}
                  {log.run_id ? (
                    <Link
                      to={`/ops/agent/runs/${log.run_id}`}
                      data-testid={`audit-run-link-${log.id}`}
                    >
                      查看 Agent Run
                    </Link>
                  ) : null}
                </Space>
                <Space wrap align="start" style={{ width: '100%' }}>
                  <div style={{ flex: 1, minWidth: 260 }}>
                    <Typography.Text strong>变更前（脱敏）</Typography.Text>
                    <pre
                      data-testid={`audit-before-${log.id}`}
                      style={{
                        margin: '4px 0 0',
                        padding: 8,
                        background: '#fafafa',
                        borderRadius: 6,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 160,
                        overflow: 'auto',
                      }}
                    >
                      {log.before_json != null ? formatSanitizedJson(log.before_json) : '无'}
                    </pre>
                  </div>
                  <div style={{ flex: 1, minWidth: 260 }}>
                    <Typography.Text strong>变更后（脱敏）</Typography.Text>
                    <pre
                      data-testid={`audit-after-${log.id}`}
                      style={{
                        margin: '4px 0 0',
                        padding: 8,
                        background: '#fafafa',
                        borderRadius: 6,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 160,
                        overflow: 'auto',
                      }}
                    >
                      {log.after_json != null ? formatSanitizedJson(log.after_json) : '无'}
                    </pre>
                  </div>
                </Space>
              </Space>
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
            showTotal={(count) => `共 ${count} 条审计`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}
    </Space>
  );
}
