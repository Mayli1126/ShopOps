import { useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsMarketingApi } from '@/api/marketing';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import { CouponFormModal } from './components/CouponFormModal';
import { CouponIncreaseQuantityModal } from './components/CouponIncreaseQuantityModal';
import { MarketingDirectActionButton } from './components/MarketingDirectActionButton';
import { MarketingProposalButton } from './components/MarketingProposalButton';
import {
  canEditCouponStatus,
  canEndCouponStatus,
  canIncreaseCouponQuantityStatus,
  canManageMarketing,
  canPauseCouponStatus,
  canPublishCouponStatus,
  canResumeCouponStatus,
  couponBenefitText,
  couponRemainingQuantity,
  couponScopeLabel,
  couponStatusColor,
  couponStatusLabel,
  couponThresholdText,
  couponTypeLabel,
} from './marketingUtils';

export function OpsCouponDetailPage() {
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
    id && !platformAdmin ? `ops-coupon:${id}:${selectedStoreId ?? ''}` : '',
    (signal) => opsMarketingApi.getCoupon(id as string, { signal }),
  );
  usePageTitle('优惠券详情 - ShopOps 运营端', '查看优惠券条款/统计并处理审批与状态。');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入优惠券管理"
        description="优惠券管理属于店铺业务页面，平台管理员不能进入店铺营销操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载优惠券详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该优惠券"
          description="当前账号没有查看该店铺优惠券的权限。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="优惠券不存在"
          description="优惠券不存在或对当前账号不可见。"
          action={
            <Link to="/ops/coupons">
              <Button type="primary">返回优惠券列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="优惠券详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={resource.retry}
      />
    );
  }

  const coupon = resource.data;
  if (!coupon) {
    return (
      <StateView
        kind="not-found"
        title="优惠券不存在"
        description="未找到可展示的优惠券。"
        action={
          <Link to="/ops/coupons">
            <Button type="primary">返回优惠券列表</Button>
          </Link>
        }
      />
    );
  }

  const hasDetailStats =
    coupon.stats != null ||
    coupon.used_quantity != null ||
    coupon.locked_quantity != null ||
    coupon.used_amount_cents != null;

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-coupon-detail"
    >
      <Link to="/ops/coupons">返回优惠券列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>优惠券详情</Typography.Title>
          <Space wrap>
            <Typography.Text strong>{coupon.name}</Typography.Text>
            <Tag
              color={couponStatusColor(coupon.status)}
              data-testid="ops-coupon-detail-status"
            >
              {couponStatusLabel(coupon.status)}
            </Tag>
            <Tag>{couponTypeLabel(coupon.coupon_type)}</Tag>
            {coupon.version != null ? <Tag>版本：v{coupon.version}</Tag> : null}
            {!canWrite ? <Tag>只读</Tag> : null}
          </Space>
          {coupon.approval_id ? (
            <div style={{ marginTop: 8 }}>
              <Link
                to={`/ops/approvals/${coupon.approval_id}`}
                data-testid="ops-coupon-approval-link"
              >
                查看关联审批
              </Link>
            </div>
          ) : null}
        </div>
        <Space wrap>
          {canWrite && canEditCouponStatus(coupon.status) ? (
            <Button data-testid="coupon-edit" onClick={() => setEditOpen(true)}>
              编辑条款
            </Button>
          ) : null}
          {canWrite && canPublishCouponStatus(coupon.status) ? (
            <MarketingProposalButton
              scopeKey={`ops:coupon:publish:${coupon.id}`}
              actionType="PUBLISH_COUPON"
              params={{ coupon_id: coupon.id }}
              summary={`提交优惠券发布审批：${coupon.name}`}
              label="提交发布审批"
              testId="coupon-publish"
              onSuccess={(proposal) => {
                setNotice({
                  text: '已提交优惠券发布审批提案，已刷新详情；最终状态以审批中心为准。',
                  approvalId: proposal.approval_id,
                });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canIncreaseCouponQuantityStatus(coupon.status) ? (
            <Button
              data-testid="coupon-increase-quantity"
              onClick={() => setIncreaseOpen(true)}
            >
              增发发行量审批
            </Button>
          ) : null}
          {canWrite && canPauseCouponStatus(coupon.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:coupon:pause:${coupon.id}`}
              label="暂停优惠券"
              testId="coupon-pause"
              onAction={(key) => opsMarketingApi.pauseCoupon(coupon.id, key)}
              onSuccess={() => {
                setNotice({ text: '已暂停优惠券（ACTIVE→PAUSED），已领券仍可用；已刷新详情。' });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canResumeCouponStatus(coupon.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:coupon:resume:${coupon.id}`}
              label="恢复优惠券"
              testId="coupon-resume"
              onAction={(key) => opsMarketingApi.resumeCoupon(coupon.id, key)}
              onSuccess={() => {
                setNotice({ text: '已恢复优惠券（PAUSED→ACTIVE），已刷新详情。' });
                resource.retry();
              }}
            />
          ) : null}
          {canWrite && canEndCouponStatus(coupon.status) ? (
            <MarketingDirectActionButton
              scopeKey={`ops:coupon:end:${coupon.id}`}
              label="结束优惠券"
              testId="coupon-end"
              danger
              onAction={(key) => opsMarketingApi.endCoupon(coupon.id, key)}
              onSuccess={() => {
                setNotice({ text: '已结束优惠券（ENDED），停止新领取，已领券仍按有效期使用。' });
                resource.retry();
              }}
            />
          ) : null}
        </Space>
      </div>

      {coupon.status === 'REJECTED' ? (
        <Alert
          type="info"
          showIcon
          message="已拒绝：请先编辑条款保存后回到 DRAFT，再重新提交发布审批。"
          data-testid="coupon-rejected-hint"
        />
      ) : null}
      {notice ? (
        <Alert
          type="success"
          showIcon
          message={notice.text}
          description={
            notice.approvalId ? (
              <Link to={`/ops/approvals/${notice.approvalId}`} data-testid="coupon-proposal-link">
                前往审批中心查看（{notice.approvalId}）
              </Link>
            ) : undefined
          }
          data-testid="coupon-detail-notice"
        />
      ) : null}

      <Card title="优惠券条款" size="small">
        <Space direction="vertical" size="small">
          <Space wrap size="middle">
            <Typography.Text>类型：{couponTypeLabel(coupon.coupon_type)}</Typography.Text>
            <Typography.Text>{couponThresholdText(coupon.threshold_cents)}</Typography.Text>
            <Typography.Text>{couponBenefitText(coupon)}</Typography.Text>
            <Typography.Text>
              适用范围：{couponScopeLabel(coupon.scope_type)}
            </Typography.Text>
          </Space>
          {coupon.scope_ids_json && coupon.scope_ids_json.length > 0 ? (
            <Space wrap>
              {coupon.scope_ids_json.map((scopeId) => (
                <Tag key={scopeId}>{scopeId}</Tag>
              ))}
            </Space>
          ) : null}
          <Space wrap size="middle">
            <Typography.Text>发行总量：{coupon.total_quantity}</Typography.Text>
            <Typography.Text>已领取：{coupon.claimed_quantity}</Typography.Text>
            <Typography.Text>剩余可领：{couponRemainingQuantity(coupon)}</Typography.Text>
            <Typography.Text>每人限领：{coupon.per_user_limit ?? '—'}</Typography.Text>
          </Space>
          <Space wrap size="middle">
            <Typography.Text type="secondary">
              领取时间：{formatDateTime(coupon.claim_start_at)} ~{' '}
              {formatDateTime(coupon.claim_end_at)}
            </Typography.Text>
            <Typography.Text type="secondary">
              使用时间：{formatDateTime(coupon.use_start_at)} ~{' '}
              {formatDateTime(coupon.use_end_at)}
            </Typography.Text>
          </Space>
        </Space>
      </Card>

      <Card title="领取/核销统计摘要" size="small" data-testid="coupon-stats-card">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Space wrap size="middle">
            <Typography.Text>发行总量：{coupon.total_quantity}</Typography.Text>
            <Typography.Text>已领取：{coupon.claimed_quantity}</Typography.Text>
            <Typography.Text>剩余可领：{couponRemainingQuantity(coupon)}</Typography.Text>
            {coupon.used_quantity != null ? (
              <Typography.Text>已核销：{coupon.used_quantity}</Typography.Text>
            ) : null}
            {coupon.locked_quantity != null ? (
              <Typography.Text>已锁定：{coupon.locked_quantity}</Typography.Text>
            ) : null}
            {coupon.used_amount_cents != null ? (
              <Typography.Text>已核销金额：{coupon.used_amount_cents} 分</Typography.Text>
            ) : null}
          </Space>
          {coupon.stats ? (
            <pre
              data-testid="coupon-stats-json"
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
              {formatSanitizedJson(coupon.stats)}
            </pre>
          ) : null}
          {!hasDetailStats ? (
            <Typography.Text type="secondary">
              当前详情仅返回领取数量统计；核销/优惠金额等明细以后端统计字段为准。
            </Typography.Text>
          ) : null}
        </Space>
      </Card>

      {editOpen ? (
        <CouponFormModal
          mode="edit"
          coupon={coupon}
          onClose={() => setEditOpen(false)}
          onSuccess={() => {
            const wasRejected = coupon.status === 'REJECTED';
            setEditOpen(false);
            setNotice({
              text: wasRejected
                ? '优惠券已保存并回到 DRAFT，请重新提交发布审批。'
                : '优惠券条款已保存，已刷新详情。',
            });
            resource.retry();
          }}
        />
      ) : null}

      {increaseOpen ? (
        <CouponIncreaseQuantityModal
          coupon={coupon}
          onClose={() => setIncreaseOpen(false)}
          onSuccess={(proposal) => {
            setIncreaseOpen(false);
            setNotice({
              text: '已提交增发发行量审批提案，已刷新详情；最终状态以审批中心为准。',
              approvalId: proposal.approval_id,
            });
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
