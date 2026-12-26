import { useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsMarketingApi, type FlashSaleItemView } from '@/api/marketing';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import { FlashSaleFormModal } from './components/FlashSaleFormModal';
import { FlashSaleIncreaseStockModal } from './components/FlashSaleIncreaseStockModal';
import { MarketingDirectActionButton } from './components/MarketingDirectActionButton';
import { MarketingProposalButton } from './components/MarketingProposalButton';
import {
  canEditFlashSaleStatus,
  canEndFlashSaleStatus,
  canIncreaseFlashSaleStockStatus,
  canManageMarketing,
  canPauseFlashSaleStatus,
  canPublishFlashSaleStatus,
  canResumeFlashSaleStatus,
  flashSaleRecordStatusColor,
  flashSaleRecordStatusLabel,
  flashSaleStatusColor,
  flashSaleStatusLabel,
} from './marketingUtils';

export function OpsFlashSaleDetailPage() {
  const { id } = useParams<{ id: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageMarketing(storeRole, user?.platform_role);
  const [editOpen, setEditOpen] = useState(false);
  const [increaseOpen, setIncreaseOpen] = useState(false);
  const [notice, setNotice] = useState<{ text: string; approvalId?: string } | null>(null);

  const resource = useConsumerResource(
    id && !platformAdmin ? `ops-flash-sale:${id}:${selectedStoreId ?? ''}` : '',
    (signal) => opsMarketingApi.getFlashSale(id as string, { signal }),
  );
  usePageTitle('秒杀活动详情 - ShopOps 运营端', '查看秒杀活动条目/记录/统计并处理审批与状态。');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入秒杀管理"
        description="秒杀管理属于店铺业务页面，平台管理员不能进入店铺营销操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载秒杀活动详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该秒杀活动"
          description="当前账号没有查看该店铺秒杀活动的权限。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="秒杀活动不存在"
          description="秒杀活动不存在或对当前账号不可见。"
          action={
            <Link to="/ops/flash-sales">
              <Button type="primary">返回秒杀活动列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="秒杀活动详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={resource.retry}
      />
    );
  }

  const activity = resource.data;
  if (!activity) {
    return (
      <StateView
        kind="not-found"
        title="秒杀活动不存在"
        description="未找到可展示的秒杀活动。"
        action={
          <Link to="/ops/flash-sales">
            <Button type="primary">返回秒杀活动列表</Button>
          </Link>
        }
      />
    );
  }

  const items = activity.items ?? [];
  const records = activity.records ?? [];
  const totalStock = items.reduce((sum, item) => sum + (item.activity_stock ?? 0), 0);
  const remainingStock = items.reduce((sum, item) => sum + (item.remaining_stock ?? 0), 0);
  const hasStats = Boolean(activity.records_summary || activity.stats);

  const itemColumns: ColumnsType<FlashSaleItemView> = [
    {
      title: 'SKU',
      key: 'sku',
      render: (_: unknown, item) => (
        <Space direction="vertical" size={2}>
          <Typography.Text strong>
            {item.product_title || item.sku_code || `SKU ${item.sku_id}`}
          </Typography.Text>
          <Typography.Text type="secondary">SKU ID：{item.sku_id}</Typography.Text>
        </Space>
      ),
    },
    {
      title: '秒杀价',
      key: 'price',
      render: (_: unknown, item) => formatPriceCents(item.sale_price_cents),
    },
    { title: '活动库存', dataIndex: 'activity_stock', key: 'activity_stock' },
    { title: '剩余库存', dataIndex: 'remaining_stock', key: 'remaining_stock' },
    { title: '每人限购', dataIndex: 'per_user_limit', key: 'per_user_limit' },
    {
      title: '叠加优惠券',
      key: 'allow_coupon',
      render: (_: unknown, item) => (item.allow_coupon ? '允许' : '不叠加'),
    },
    {
      title: '售罄',
      key: 'sold_out',
      render: (_: unknown, item) =>
        item.remaining_stock <= 0 || item.sold_out_at ? (
          <Space direction="vertical" size={0}>
            <Tag color="default">已售罄</Tag>
            {item.sold_out_at ? (
              <Typography.Text type="secondary">
                {formatDateTime(item.sold_out_at)}
              </Typography.Text>
            ) : null}
          </Space>
        ) : (
          '未售罄'
        ),
    },
  ];

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-flash-sale-detail"
    >
      <Link to="/ops/flash-sales">返回秒杀活动列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>秒杀活动详情</Typography.Title>
          <Space wrap>
            <Typography.Text strong>{activity.name}</Typography.Text>
            <Tag
              color={flashSaleStatusColor(activity.status)}
              data-testid="ops-flash-sale-detail-status"
            >
              {flashSaleStatusLabel(activity.status)}
            </Tag>
            {activity.version != null ? <Tag>版本：v{activity.version}</Tag> : null}
            {!canWrite ? <Tag>只读</Tag> : null}
          </Space>
          <Space wrap size="middle" style={{ marginTop: 8 }}>
            <Typography.Text type="secondary">
              开始：{formatDateTime(activity.start_at)}
            </Typography.Text>
            <Typography.Text type="secondary">
              结束：{formatDateTime(activity.end_at)}
            </Typography.Text>
            {activity.approval_id ? (
              <Link
                to={`/ops/approvals/${activity.approval_id}`}
                data-testid="ops-flash-sale-approval-link"
              >
                查看关联审批
              </Link>
            ) : null}
          </Space>
        </div>
        <Space wrap>
          {canWrite && canEditFlashSaleStatus(activity.status) ? (
            <Button data-testid="flash-sale-edit" onClick={() => setEditOpen(true)}>
              编辑条款
            </Button>
          ) : null}
          {canWrite && canPublishFlashSaleStatus(activity.status) ? (
            <MarketingProposalButton
              scopeKey={`ops:flash-sale:publish:${activity.id}`}
              actionType="PUBLISH_FLASH_SALE"
              params={{ activity_id: activity.id }}
              summary={`提交秒杀活动发布审批：${activity.name}`}
              label="提交发布审批"
              testId="flash-sale-publish"
              onSuccess={(proposal) => {
                setNotice({
                  text: '已提交发布审批提案，已刷新活动详情；最终状态以审批中心为准。',
                  approvalId: proposal.approval_id,
                });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canIncreaseFlashSaleStockStatus(activity.status) ? (
            <Button
              data-testid="flash-sale-increase-stock"
              onClick={() => setIncreaseOpen(true)}
            >
              加库存审批
            </Button>
          ) : null}
          {canWrite && canPauseFlashSaleStatus(activity.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:flash-sale:pause:${activity.id}`}
              label="暂停活动"
              testId="flash-sale-pause"
              onAction={(key) => opsMarketingApi.pauseFlashSale(activity.id, key)}
              onSuccess={() => {
                setNotice({ text: '已暂停秒杀活动（ACTIVE→PAUSED），已刷新详情。' });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canResumeFlashSaleStatus(activity.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:flash-sale:resume:${activity.id}`}
              label="恢复活动"
              testId="flash-sale-resume"
              onAction={(key) => opsMarketingApi.resumeFlashSale(activity.id, key)}
              onSuccess={() => {
                setNotice({ text: '已恢复秒杀活动（PAUSED→ACTIVE），已刷新详情。' });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canEndFlashSaleStatus(activity.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:flash-sale:end:${activity.id}`}
              label="结束活动"
              testId="flash-sale-end"
              danger
              onAction={(key) => opsMarketingApi.endFlashSale(activity.id, key)}
              onSuccess={() => {
                setNotice({ text: '已结束秒杀活动（ENDED），未分配库存以后端释放结果为准。' });
                resource.retry();
              }}
            />
          ) : null}
        </Space>
      </div>

      {activity.status === 'REJECTED' ? (
        <Alert
          type="info"
          showIcon
          message="已拒绝：请先编辑条款保存后回到 DRAFT，再重新提交发布审批。"
          data-testid="flash-sale-rejected-hint"
        />
      ) : null}
      {notice ? (
        <Alert
          type="success"
          showIcon
          message={notice.text}
          description={
            notice.approvalId ? (
              <Link to={`/ops/approvals/${notice.approvalId}`} data-testid="flash-sale-proposal-link">
                前往审批中心查看（{notice.approvalId}）
              </Link>
            ) : undefined
          }
          data-testid="flash-sale-detail-notice"
        />
      ) : null}

      <Card title="活动商品与库存" size="small" data-testid="flash-sale-items-card">
        <Table<FlashSaleItemView>
          rowKey="id"
          size="small"
          columns={itemColumns}
          dataSource={items}
          pagination={false}
          locale={{ emptyText: '暂无活动商品' }}
          scroll={{ x: 860 }}
        />
      </Card>

      <Card title="抢购记录摘要与统计" size="small" data-testid="flash-sale-records-summary">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Typography.Text type="secondary">
            条目库存汇总（按 items 字段）：总库存 {totalStock}，剩余 {remainingStock}。
          </Typography.Text>
          {hasStats ? (
            <pre
              data-testid="flash-sale-stats-json"
              style={{
                margin: 0,
                padding: 8,
                background: '#fafafa',
                borderRadius: 6,
                whiteSpace: 'pre-wrap',
                wordBreak: 'break-word',
                maxHeight: 220,
                overflow: 'auto',
              }}
            >
              {formatSanitizedJson({
                ...(activity.records_summary ? { records_summary: activity.records_summary } : {}),
                ...(activity.stats ? { stats: activity.stats } : {}),
              })}
            </pre>
          ) : null}
          {records.length > 0 ? (
            <Space direction="vertical" size="small" style={{ width: '100%' }}>
              {records.map((record) => (
                <Space key={record.id} wrap data-testid={`flash-sale-record-${record.id}`}>
                  <Tag color={flashSaleRecordStatusColor(record.status)}>
                    {flashSaleRecordStatusLabel(record.status)}
                  </Tag>
                  <Typography.Text>记录：{record.id}</Typography.Text>
                  <Typography.Text>数量：{record.quantity}</Typography.Text>
                  {record.order_id ? (
                    <Link to={`/ops/orders/${record.order_id}`}>
                      订单：{record.order_id}
                    </Link>
                  ) : null}
                </Space>
              ))}
            </Space>
          ) : null}
          {!hasStats && records.length === 0 ? (
            <Typography.Text type="secondary">
              后端未返回记录摘要/统计；条目库存与售罄状态以上方 items 字段为准。
            </Typography.Text>
          ) : null}
        </Space>
      </Card>

      {editOpen ? (
        <FlashSaleFormModal
          mode="edit"
          activity={activity}
          onClose={() => setEditOpen(false)}
          onSuccess={() => {
            const wasRejected = activity.status === 'REJECTED';
            setEditOpen(false);
            setNotice({
              text: wasRejected
                ? '秒杀活动已保存并回到 DRAFT，请重新提交发布审批。'
                : '秒杀活动条款已保存，已刷新活动详情。',
            });
            resource.retry();
          }}
        />
      ) : null}

      {increaseOpen ? (
        <FlashSaleIncreaseStockModal
          activity={activity}
          onClose={() => setIncreaseOpen(false)}
          onSuccess={(proposal) => {
            setIncreaseOpen(false);
            setNotice({
              text: '已提交加库存审批提案，已刷新活动详情；最终状态以审批中心为准。',
              approvalId: proposal.approval_id,
            });
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
