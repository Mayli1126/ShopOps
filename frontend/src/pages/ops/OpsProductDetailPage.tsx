import { useRef, useState } from 'react';
import { Alert, Button, Card, Space, Table, Tag, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsProductsApi } from '@/api/opsProducts';
import type {
  ActionProposalResponse,
  ComplianceResult,
  ProductSku,
  ProductVersion,
} from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  formatDateTime,
  formatPriceCents,
  formatSkuSpecs,
} from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import {
  approvalStatusColor,
  approvalStatusLabel,
} from './approvalUtils';
import { ProductActionModal, type ProductActionKind } from './components/ProductActionModal';
import { ProductFormModal } from './components/ProductFormModal';
import {
  canCheckProductComplianceStatus,
  canEditProductStatus,
  canManageProducts,
  canProposeOffline,
  canProposePriceChange,
  canProposePublish,
  canProposeRollback,
  complianceStatusColor,
  complianceStatusLabel,
  formatSnapshotJson,
  productSkuStatusLabel,
  productStatusColor,
  productStatusLabel,
  productVersionSourceLabel,
  publishProposalBlockReason,
  severityColor,
  severityLabel,
  sortProductVersionsDesc,
} from './opsProductUtils';

const PROPOSAL_LABELS: Record<ProductActionKind, string> = {
  publish: '发布审批提案',
  price: '改价审批提案',
  offline: '下架审批提案',
  rollback: '版本回滚审批提案',
};

function ComplianceCheckButton({
  productId,
  onChecked,
  onError,
}: {
  productId: string;
  onChecked: (result: ComplianceResult) => void;
  onError: (error: unknown) => void;
}) {
  const caughtRef = useRef<unknown>(null);
  const action = useIdempotentAction(`ops:product:compliance:${productId}`, async (key) => {
    try {
      return await opsProductsApi.checkCompliance(productId, key);
    } catch (caught) {
      caughtRef.current = caught;
      throw caught;
    }
  });

  const run = async () => {
    if (action.pending) return;
    caughtRef.current = null;
    const result = await action.run();
    if (result) {
      onChecked(result);
    } else if (caughtRef.current) {
      onError(caughtRef.current);
    }
  };

  return (
    <Button
      loading={action.pending}
      disabled={action.pending}
      data-testid="check-product-compliance"
      onClick={() => void run()}
    >
      {action.lastResult ? '重新检查合规' : '触发合规检查'}
    </Button>
  );
}

export function OpsProductDetailPage() {
  const { id } = useParams<{ id: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageProducts(storeRole, user?.platform_role);

  const [editOpen, setEditOpen] = useState(false);
  const [actionKind, setActionKind] = useState<ProductActionKind | null>(null);
  const [successNotice, setSuccessNotice] = useState<string | null>(null);
  const [complianceError, setComplianceError] = useState<unknown>(null);
  const [complianceResult, setComplianceResult] = useState<ComplianceResult | null>(null);
  const [proposalNotice, setProposalNotice] = useState<{
    label: string;
    approvalId: string;
  } | null>(null);

  const productResource = useConsumerResource(
    id && !platformAdmin ? `ops-product:${id}:${selectedStoreId ?? ''}` : '',
    (signal) => opsProductsApi.get(id as string, { signal }),
  );
  const versionsResource = useConsumerResource(
    id && !platformAdmin ? `ops-product-versions:${id}:${selectedStoreId ?? ''}` : '',
    (signal) =>
      opsProductsApi.listVersions(
        id as string,
        { page: 1, page_size: 100 },
        { signal },
      ),
  );
  usePageTitle('商品详情 - ShopOps 运营端', '查看商品详情、合规检查、版本历史与审批提案。');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入商品管理"
        description="商品管理属于店铺业务页面，平台管理员不能进入店铺商品操作。"
      />
    );
  }

  if (productResource.loading && !productResource.data) {
    return <StateView kind="loading" description="正在加载商品详情…" />;
  }

  if (productResource.error && !productResource.data) {
    const error = productResource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该商品"
          description="当前账号没有查看该店铺商品的权限，或商品属于其他店铺。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="商品不存在"
          description="商品不存在或对当前账号不可见。"
          action={
            <Link to="/ops/products">
              <Button type="primary">返回商品列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="商品详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={productResource.retry}
      />
    );
  }

  const product = productResource.data;
  if (!product) {
    return (
      <StateView
        kind="not-found"
        title="商品不存在"
        description="未找到可展示的商品。"
        action={
          <Link to="/ops/products">
            <Button type="primary">返回商品列表</Button>
          </Link>
        }
      />
    );
  }

  const skus = product.skus ?? [];
  const versions = sortProductVersionsDesc(versionsResource.data?.items ?? []);
  const compliance = complianceResult ?? product.compliance ?? null;
  const currentApproval = product.current_approval ?? null;
  const showPublishControl =
    canWrite && ['DRAFT', 'OFFLINE', 'PUBLISH_FAILED', 'REJECTED'].includes(product.status);
  const publishBlockReason = publishProposalBlockReason(product);

  const handleComplianceChecked = (result: ComplianceResult) => {
    setComplianceError(null);
    setComplianceResult(result);
    setProposalNotice(null);
    setSuccessNotice(
      result.status === 'PASS'
        ? `合规检查通过（v${result.version_no}）`
        : `合规检查未通过（v${result.version_no}），共 ${result.issues.length} 个问题`,
    );
    productResource.retry();
  };

  const handleProposalSuccess = (kind: ProductActionKind, result: ActionProposalResponse) => {
    setActionKind(null);
    setSuccessNotice(null);
    setProposalNotice({ label: PROPOSAL_LABELS[kind], approvalId: result.approval_id });
    productResource.retry();
  };

  const skuColumns: ColumnsType<ProductSku> = [
    { title: 'SKU 编码', dataIndex: 'sku_code', key: 'sku_code' },
    {
      title: '规格',
      key: 'spec',
      render: (_: unknown, sku) => (
        <Space wrap>
          {formatSkuSpecs(sku.spec_json).map((spec) => (
            <Tag key={spec.label}>
              {spec.label}：{spec.value}
            </Tag>
          ))}
        </Space>
      ),
    },
    {
      title: '价格',
      key: 'price',
      render: (_: unknown, sku) => formatPriceCents(sku.price_cents),
    },
    {
      title: '成本',
      key: 'cost',
      render: (_: unknown, sku) => formatPriceCents(sku.cost_cents),
    },
    {
      title: '状态',
      key: 'status',
      render: (_: unknown, sku) => <Tag>{productSkuStatusLabel(sku.status)}</Tag>,
    },
    {
      title: '可用库存',
      key: 'available',
      render: (_: unknown, sku) => (sku.available == null ? '—' : sku.available),
    },
  ];

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-product-detail"
    >
      <Link to="/ops/products">返回商品列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>商品详情</Typography.Title>
          <Space wrap>
            <Typography.Text strong>{product.title}</Typography.Text>
            <Typography.Text>SPU：{product.spu_code}</Typography.Text>
            <Tag
              color={productStatusColor(product.status)}
              data-testid="product-detail-status"
            >
              {productStatusLabel(product.status)}
            </Tag>
            <Tag
              color={complianceStatusColor(product.compliance_status)}
              data-testid="product-detail-compliance-status"
            >
              合规：{complianceStatusLabel(product.compliance_status)}
            </Tag>
            {product.risk_level ? (
              <Tag color={severityColor(product.risk_level)}>
                风险：{severityLabel(product.risk_level)}
              </Tag>
            ) : null}
            <Tag>版本：v{product.current_version_no}</Tag>
            {!canWrite ? <Tag>只读</Tag> : null}
          </Space>
        </div>
        <Space wrap>
          {canWrite && canEditProductStatus(product.status) ? (
            <Button data-testid="edit-product" onClick={() => setEditOpen(true)}>
              编辑草稿
            </Button>
          ) : null}
          {canWrite && canCheckProductComplianceStatus(product.status) ? (
            <ComplianceCheckButton
              productId={product.id}
              onChecked={handleComplianceChecked}
              onError={(caught) => setComplianceError(caught)}
            />
          ) : null}
          {showPublishControl ? (
            <Button
              type="primary"
              data-testid="propose-publish"
              disabled={!canProposePublish(product)}
              title={publishBlockReason ?? undefined}
              onClick={() => setActionKind('publish')}
            >
              提交发布审批
            </Button>
          ) : null}
          {canWrite && canProposePriceChange(product) ? (
            <Button data-testid="propose-price-change" onClick={() => setActionKind('price')}>
              提交改价审批
            </Button>
          ) : null}
          {canWrite && canProposeOffline(product) ? (
            <Button danger data-testid="propose-offline" onClick={() => setActionKind('offline')}>
              提交下架审批
            </Button>
          ) : null}
          {canWrite && canProposeRollback(product) ? (
            <Button data-testid="propose-rollback" onClick={() => setActionKind('rollback')}>
              提交版本回滚审批
            </Button>
          ) : null}
        </Space>
      </div>

      {showPublishControl && !canProposePublish(product) && publishBlockReason ? (
        <Alert
          type="info"
          showIcon
          message={publishBlockReason}
          data-testid="publish-block-reason"
        />
      ) : null}

      {successNotice ? (
        <Alert
          type="success"
          showIcon
          message={successNotice}
          data-testid="product-success-notice"
        />
      ) : null}
      {complianceError ? (
        <Alert
          type="error"
          showIcon
          message="合规检查失败"
          description={errorMessage(complianceError)}
          data-testid="product-compliance-error"
        />
      ) : null}
      {proposalNotice ? (
        <Alert
          type="success"
          showIcon
          message={`已提交${proposalNotice.label}，已刷新商品详情；最终状态以审批中心为准。`}
          description={
            <Space wrap>
              <Typography.Text>审批单 ID：{proposalNotice.approvalId}</Typography.Text>
              <Link
                to={`/ops/approvals/${proposalNotice.approvalId}`}
                data-testid="product-proposal-approval-link"
              >
                前往审批中心查看
              </Link>
            </Space>
          }
          data-testid="product-proposal-notice"
        />
      ) : null}

      {currentApproval ? (
        <Card title="当前审批" size="small" data-testid="product-current-approval">
          <Space wrap size="middle">
            <Tag color={approvalStatusColor(currentApproval.status)}>
              {approvalStatusLabel(currentApproval.status)}
            </Tag>
            <Typography.Text>{currentApproval.action_type}</Typography.Text>
            <Typography.Text type="secondary">
              {currentApproval.summary || '无摘要'}
            </Typography.Text>
            <Link
              to={`/ops/approvals/${currentApproval.id}`}
              data-testid="product-current-approval-link"
            >
              查看审批详情
            </Link>
          </Space>
        </Card>
      ) : null}

      <Card title="商品信息" size="small">
        <Space direction="vertical" size="small">
          <Space wrap size="middle">
            <Typography.Text>商品 ID：{product.id}</Typography.Text>
            {product.category_id ? (
              <Typography.Text>类目 ID：{product.category_id}</Typography.Text>
            ) : null}
            {product.brand ? <Typography.Text>品牌：{product.brand}</Typography.Text> : null}
            {product.created_at ? (
              <Typography.Text type="secondary">
                创建时间：{formatDateTime(product.created_at)}
              </Typography.Text>
            ) : null}
            {product.updated_at ? (
              <Typography.Text type="secondary">
                更新时间：{formatDateTime(product.updated_at)}
              </Typography.Text>
            ) : null}
          </Space>
          {product.description ? (
            <Typography.Text style={{ whiteSpace: 'pre-wrap' }}>
              描述：{product.description}
            </Typography.Text>
          ) : (
            <Typography.Text type="secondary">暂无商品描述</Typography.Text>
          )}
          {product.selling_points_json && product.selling_points_json.length > 0 ? (
            <Space wrap>
              {product.selling_points_json.map((point, index) => (
                <Tag key={`${point}-${index}`}>{point}</Tag>
              ))}
            </Space>
          ) : null}
          {product.images_json && product.images_json.length > 0 ? (
            <Space direction="vertical" size={2}>
              <Typography.Text type="secondary">图片地址：</Typography.Text>
              {product.images_json.map((image, index) => (
                <Typography.Text key={`${image}-${index}`} type="secondary">
                  {image}
                </Typography.Text>
              ))}
            </Space>
          ) : null}
        </Space>
      </Card>

      <Card title="SKU 明细" size="small" data-testid="product-skus-card">
        <Table<ProductSku>
          rowKey="id"
          size="small"
          columns={skuColumns}
          dataSource={skus}
          pagination={false}
          locale={{ emptyText: '暂无 SKU' }}
          scroll={{ x: 720 }}
        />
      </Card>

      <Card title="合规检查" size="small" data-testid="product-compliance-card">
        {!compliance ? (
          <Typography.Text type="secondary">
            尚未进行合规检查；点击“触发合规检查”后由后端对当前版本执行检查。
          </Typography.Text>
        ) : (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Space wrap>
              <Tag
                color={complianceStatusColor(compliance.status)}
                data-testid="compliance-result-status"
              >
                {complianceStatusLabel(compliance.status)}
              </Tag>
              <Typography.Text>检查版本：v{compliance.version_no}</Typography.Text>
              {compliance.checker_version ? (
                <Typography.Text type="secondary">
                  检查器：{compliance.checker_version}
                </Typography.Text>
              ) : null}
              {compliance.checked_at ? (
                <Typography.Text type="secondary">
                  检查时间：{formatDateTime(compliance.checked_at)}
                </Typography.Text>
              ) : null}
            </Space>
            {compliance.issues.length === 0 ? (
              <Typography.Text type="secondary">未发现合规问题。</Typography.Text>
            ) : (
              <Space direction="vertical" size="small" style={{ width: '100%' }}>
                {compliance.issues.map((issue, index) => (
                  <div
                    key={`${issue.code}-${index}`}
                    data-testid={`compliance-issue-${index}`}
                    style={{ padding: 8, border: '1px solid #f0f0f0', borderRadius: 6 }}
                  >
                    <Space direction="vertical" size={2}>
                      <Space wrap>
                        <Tag color={severityColor(issue.severity)}>
                          {severityLabel(issue.severity)} / {issue.severity}
                        </Tag>
                        <Typography.Text strong>{issue.code}</Typography.Text>
                        {issue.field ? (
                          <Typography.Text type="secondary">字段：{issue.field}</Typography.Text>
                        ) : null}
                      </Space>
                      <Typography.Text>{issue.message}</Typography.Text>
                      {issue.suggestion ? (
                        <Typography.Text type="secondary">
                          建议：{issue.suggestion}
                        </Typography.Text>
                      ) : null}
                    </Space>
                  </div>
                ))}
              </Space>
            )}
          </Space>
        )}
      </Card>

      <Card title="版本历史" size="small" data-testid="product-versions-card">
        {versionsResource.loading && !versionsResource.data ? (
          <StateView kind="loading" description="正在加载版本历史…" />
        ) : versionsResource.error && !versionsResource.data ? (
          <StateView
            kind="error"
            title="版本历史加载失败"
            description={errorMessage(versionsResource.error)}
            error={versionsResource.error instanceof Error ? versionsResource.error : null}
            onRetry={versionsResource.retry}
          />
        ) : versions.length === 0 ? (
          <Typography.Text type="secondary">暂无版本历史。</Typography.Text>
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {versions.map((version: ProductVersion) => (
              <div
                key={`${version.version_no}-${version.id ?? ''}`}
                data-testid={`product-version-${version.version_no}`}
                style={{ padding: 10, border: '1px solid #f0f0f0', borderRadius: 6 }}
              >
                <Space direction="vertical" size="small" style={{ width: '100%' }}>
                  <Space wrap>
                    <Tag color="blue">v{version.version_no}</Tag>
                    <Tag>{productVersionSourceLabel(version.source)}</Tag>
                    {version.created_at ? (
                      <Typography.Text type="secondary">
                        创建时间：{formatDateTime(version.created_at)}
                      </Typography.Text>
                    ) : null}
                    {version.operator_id ? (
                      <Typography.Text type="secondary">
                        操作人：{version.operator_id}
                      </Typography.Text>
                    ) : null}
                  </Space>
                  <Typography.Text strong>快照</Typography.Text>
                  <pre
                    data-testid={`product-version-snapshot-${version.version_no}`}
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
                    {formatSnapshotJson(version.snapshot_json)}
                  </pre>
                  <Typography.Text strong>合规快照</Typography.Text>
                  {version.compliance_json ? (
                    <pre
                      data-testid={`product-version-compliance-${version.version_no}`}
                      style={{
                        margin: 0,
                        padding: 8,
                        background: '#fafafa',
                        borderRadius: 6,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 180,
                        overflow: 'auto',
                      }}
                    >
                      {formatSnapshotJson(version.compliance_json)}
                    </pre>
                  ) : (
                    <Typography.Text type="secondary">无合规快照</Typography.Text>
                  )}
                </Space>
              </div>
            ))}
          </Space>
        )}
      </Card>

      {editOpen ? (
        <ProductFormModal
          mode="edit"
          product={product}
          onClose={() => setEditOpen(false)}
          onSuccess={() => {
            setEditOpen(false);
            setComplianceResult(null);
            setProposalNotice(null);
            setSuccessNotice('商品草稿已保存并刷新详情；合规状态已重置，请重新检查。');
            productResource.retry();
          }}
        />
      ) : null}

      {actionKind ? (
        <ProductActionModal
          kind={actionKind}
          product={product}
          versions={versions}
          onClose={() => setActionKind(null)}
          onSuccess={(result) => handleProposalSuccess(actionKind, result)}
        />
      ) : null}
    </Space>
  );
}
