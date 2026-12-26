import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Drawer, Input, Pagination, Select, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useSearchParams } from 'react-router-dom';
import { adsApi, type AdImportBatchWithApproval } from '@/api/ads';
import { errorMessage, isApiError } from '@/api/errors';
import type { AdImportStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { AdImportRejectModal } from './components/AdImportRejectModal';
import { AdImportUploadModal } from './components/AdImportUploadModal';
import {
  AD_IMPORT_STATUSES,
  AD_IMPORT_STATUS_LABELS,
  AD_SORT_OPTIONS,
  adImportModeLabel,
  adImportStatusColor,
  adImportStatusLabel,
  buildAdImportsParams,
  canApplyImport,
  canManageAds,
  canRejectImport,
  parseAdImportsParams,
  type AdImportsUrlState,
} from './adsUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...AD_IMPORT_STATUSES.map((status) => ({
    value: status,
    label: AD_IMPORT_STATUS_LABELS[status],
  })),
];

type ImportErrorRow = NonNullable<AdImportBatchWithApproval['errors']>[number];

function ImportApplyButton({
  batch,
  onApplied,
}: {
  batch: AdImportBatchWithApproval;
  onApplied: (batch: AdImportBatchWithApproval) => void;
}) {
  const action = useIdempotentAction(`ops:ad-import:apply:${batch.id}`, (key) =>
    adsApi.applyImport(batch.id, key),
  );

  const run = async () => {
    if (action.pending) return;
    const result = await action.run();
    if (result) onApplied(result);
  };

  return (
    <Space direction="vertical" size="small" align="start">
      <Button
        type="primary"
        size="small"
        loading={action.pending}
        disabled={action.pending}
        data-testid={`apply-import-${batch.id}`}
        onClick={() => void run()}
      >
        人工应用
      </Button>
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message={errorMessage(action.error)}
          data-testid={`import-apply-error-${batch.id}`}
        />
      ) : null}
    </Space>
  );
}

function AdImportDetailDrawer({
  batchId,
  onClose,
}: {
  batchId: string;
  onClose: () => void;
}) {
  const resource = useConsumerResource<AdImportBatchWithApproval>(
    `ad-import-detail:${batchId}`,
    (signal) => adsApi.getImport(batchId, { signal }),
  );
  const batch = resource.data;

  const errorColumns: ColumnsType<ImportErrorRow> = [
    { title: '行号', dataIndex: 'row_no', key: 'row_no', render: (v) => v ?? '—' },
    { title: '错误码', dataIndex: 'error_code', key: 'error_code', render: (v) => v ?? '—' },
    { title: '说明', dataIndex: 'message', key: 'message', render: (v) => v ?? '—' },
  ];

  return (
    <Drawer
      open
      title="导入批次详情"
      width={700}
      onClose={onClose}
      destroyOnHidden
    >
      <Space
        direction="vertical"
        size="middle"
        style={{ width: '100%' }}
        data-testid="ad-import-detail-drawer"
      >
        {resource.loading && !batch ? (
          <StateView kind="loading" description="正在加载导入批次详情…" />
        ) : resource.error && !batch ? (
          isApiError(resource.error) && resource.error.httpStatus === 404 ? (
            <StateView
              kind="not-found"
              title="导入批次不存在"
              description="导入批次不存在或对当前账号不可见。"
            />
          ) : isApiError(resource.error) && resource.error.httpStatus === 403 ? (
            <StateView
              kind="forbidden"
              title="无权查看导入批次"
              description="当前账号没有查看该店铺导入批次的权限。"
            />
          ) : (
            <StateView
              kind="error"
              title="导入批次详情加载失败"
              description={errorMessage(resource.error)}
              error={resource.error instanceof Error ? resource.error : null}
              onRetry={resource.retry}
            />
          )
        ) : batch ? (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            <Space wrap>
              <Tag color={adImportStatusColor(batch.status)}>
                {adImportStatusLabel(batch.status)}
              </Tag>
              <Tag>{adImportModeLabel(batch.import_mode)}</Tag>
              <Typography.Text strong>批次：{batch.id}</Typography.Text>
            </Space>
            <Space wrap size="middle">
              <Typography.Text>文件：{batch.file_name || '—'}</Typography.Text>
              <Typography.Text type="secondary">SHA-256：{batch.file_sha256}</Typography.Text>
            </Space>
            <Space wrap size="middle">
              <Typography.Text>总行数：{batch.total_rows ?? 0}</Typography.Text>
              <Typography.Text>已应用：{batch.applied_rows ?? 0}</Typography.Text>
              <Typography.Text>跳过：{batch.skipped_rows ?? 0}</Typography.Text>
              <Typography.Text>错误行：{batch.error_rows ?? batch.errors?.length ?? 0}</Typography.Text>
              <Typography.Text type="secondary">
                创建：{formatDateTime(batch.created_at)}
              </Typography.Text>
              <Typography.Text type="secondary">
                完成：{formatDateTime(batch.finished_at)}
              </Typography.Text>
            </Space>
            {batch.status === 'CONFIRM_PENDING' || batch.approval_id ? (
              <Typography.Text>
                审批确认：
                {batch.approval_id ? (
                  <Link
                    to={`/ops/approvals/${batch.approval_id}`}
                    data-testid="import-detail-approval-link"
                  >
                    前往审批中心查看
                  </Link>
                ) : (
                  <Link to="/ops/approvals" data-testid="import-detail-approval-link">
                    前往审批中心查看
                  </Link>
                )}
              </Typography.Text>
            ) : null}
            <div data-testid="ad-import-detail-errors">
              <Typography.Text strong>错误行</Typography.Text>
              <Table<ImportErrorRow>
                rowKey={(row) =>
                  `${row.row_no ?? 'n'}-${row.error_code ?? ''}-${row.message ?? ''}`
                }
                size="small"
                columns={errorColumns}
                dataSource={batch.errors ?? []}
                pagination={false}
                locale={{ emptyText: '无错误行' }}
                style={{ marginTop: 6 }}
              />
            </div>
          </Space>
        ) : null}
      </Space>
    </Drawer>
  );
}

export function OpsAdsImportsPage() {
  usePageTitle('广告导入 - ShopOps 运营端', '上传广告 CSV、校验错误行并人工应用或拒绝批次。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageAds(storeRole, user?.platform_role);

  const [uploadOpen, setUploadOpen] = useState(false);
  const [selectedBatchId, setSelectedBatchId] = useState<string | null>(null);
  const [rejectingBatch, setRejectingBatch] = useState<AdImportBatchWithApproval | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const state = useMemo(
    () => parseAdImportsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ad-imports:${selectedStoreId ?? ''}:${state.status}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      adsApi.listImports(
        {
          status: state.status || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<AdImportsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: AdImportsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildAdImportsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => setSearchParams(new URLSearchParams()), [setSearchParams]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入广告管理"
        description="广告导入属于店铺业务页面，平台管理员不能进入店铺广告操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载广告导入批次…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看广告导入批次"
          description="当前账号没有访问该店铺广告导入批次的权限。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="广告导入批次加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const batches = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-ads-imports-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>广告导入批次</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            CSV 上传仅校验并创建批次，不应用数据；STORE_ADMIN/OPS 可上传、人工应用（仅 READY）或拒绝，CS/APPROVER 只读。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          <Link to="/ops/ads">
            <Button>返回广告分析</Button>
          </Link>
          {canWrite ? (
            <Button
              type="primary"
              data-testid="open-ad-import-upload"
              onClick={() => setUploadOpen(true)}
            >
              上传 CSV
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ad-imports-notice" />
      ) : null}

      <Space wrap data-testid="ad-import-filters">
        <Select
          aria-label="筛选导入状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: AdImportStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...AD_SORT_OPTIONS]}
          onChange={(sort: '-created_at' | 'created_at') => update({ sort })}
          style={{ minWidth: 140 }}
        />
        <Button
          onClick={resetFilters}
          disabled={!hasFilters && state.page === 1 && state.sort === '-created_at'}
        >
          重置筛选
        </Button>
      </Space>

      {batches.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无导入批次"
          description={hasFilters ? '当前筛选条件下没有导入批次。' : '当前店铺暂无广告导入批次。'}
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
          {batches.map((batch) => (
            <Card key={batch.id} size="small" data-testid={`ad-import-card-${batch.id}`}>
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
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
                        color={adImportStatusColor(batch.status)}
                        data-testid={`import-status-${batch.id}`}
                      >
                        {adImportStatusLabel(batch.status)}
                      </Tag>
                      <Tag>{adImportModeLabel(batch.import_mode)}</Tag>
                      <Typography.Text strong>批次：{batch.id}</Typography.Text>
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text>文件：{batch.file_name || '—'}</Typography.Text>
                      <Typography.Text type="secondary">
                        总行数：{batch.total_rows ?? 0}
                      </Typography.Text>
                      <Typography.Text>已应用：{batch.applied_rows ?? 0}</Typography.Text>
                      <Typography.Text>跳过：{batch.skipped_rows ?? 0}</Typography.Text>
                      <Typography.Text>
                        错误行：{batch.error_rows ?? batch.errors?.length ?? 0}
                      </Typography.Text>
                    </Space>
                    <Space wrap size="middle">
                      <Typography.Text type="secondary">
                        创建时间：{formatDateTime(batch.created_at)}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        完成时间：{formatDateTime(batch.finished_at)}
                      </Typography.Text>
                      <Typography.Text type="secondary">
                        SHA-256：{batch.file_sha256.slice(0, 16)}…
                      </Typography.Text>
                    </Space>
                    {batch.status === 'CONFIRM_PENDING' || batch.approval_id ? (
                      <Link
                        to={
                          batch.approval_id
                            ? `/ops/approvals/${batch.approval_id}`
                            : '/ops/approvals'
                        }
                        data-testid={`import-approval-link-${batch.id}`}
                      >
                        前往审批中心查看
                      </Link>
                    ) : null}
                  </Space>
                  <Space wrap align="start">
                    <Button
                      data-testid={`view-import-${batch.id}`}
                      onClick={() => setSelectedBatchId(batch.id)}
                    >
                      查看详情
                    </Button>
                    {canWrite && canApplyImport(batch.status) ? (
                      <ImportApplyButton
                        batch={batch}
                        onApplied={(result) => {
                          setNotice(
                            `批次已应用：applied=${result.applied_rows ?? 0}，skipped=${result.skipped_rows ?? 0}，状态：${adImportStatusLabel(result.status)}；已刷新列表。`,
                          );
                          resource.retry();
                        }}
                      />
                    ) : null}
                    {canWrite && canRejectImport(batch.status) ? (
                      <Button
                        danger
                        data-testid={`reject-import-${batch.id}`}
                        onClick={() => setRejectingBatch(batch)}
                      >
                        拒绝
                      </Button>
                    ) : null}
                  </Space>
                </div>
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
            showTotal={(count) => `共 ${count} 个批次`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {uploadOpen ? (
        <AdImportUploadModal
          onClose={() => setUploadOpen(false)}
          onSuccess={(batch) => {
            setUploadOpen(false);
            setNotice(
              batch.status === 'REJECTED'
                ? `导入批次校验未通过，已生成 ${batch.error_rows ?? batch.errors?.length ?? 0} 条错误行，已刷新列表。`
                : `导入批次已创建（${adImportStatusLabel(batch.status)}），已刷新列表。`,
            );
            resource.retry();
          }}
        />
      ) : null}

      {rejectingBatch ? (
        <AdImportRejectModal
          batch={rejectingBatch}
          onClose={() => setRejectingBatch(null)}
          onSuccess={() => {
            setRejectingBatch(null);
            setNotice('导入批次已拒绝，已刷新列表。');
            resource.retry();
          }}
        />
      ) : null}

      {selectedBatchId ? (
        <AdImportDetailDrawer
          batchId={selectedBatchId}
          onClose={() => setSelectedBatchId(null)}
        />
      ) : null}
    </Space>
  );
}
