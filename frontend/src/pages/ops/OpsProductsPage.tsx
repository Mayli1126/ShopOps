import { useCallback, useMemo, useState } from 'react';
import { Alert, Button, Card, Input, Pagination, Select, Space, Tag, Typography } from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsProductsApi } from '@/api/opsProducts';
import type { Product, ProductStatus } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime, formatPriceCents } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { ProductFormModal } from './components/ProductFormModal';
import {
  PRODUCT_SORT_OPTIONS,
  PRODUCT_STATUSES,
  PRODUCT_STATUS_LABELS,
  buildOpsProductsParams,
  canEditProductStatus,
  canManageProducts,
  complianceStatusColor,
  complianceStatusLabel,
  parseOpsProductsParams,
  productStatusColor,
  productStatusLabel,
  severityColor,
  severityLabel,
  type OpsProductsUrlState,
} from './opsProductUtils';

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...PRODUCT_STATUSES.map((status) => ({ value: status, label: PRODUCT_STATUS_LABELS[status] })),
];

export function OpsProductsPage() {
  usePageTitle('商品管理 - ShopOps 运营端', '管理本店商品草稿、合规、版本与审批提案。');
  const [searchParams, setSearchParams] = useSearchParams();
  const searchKey = searchParams.toString();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const canWrite = canManageProducts(storeRole, user?.platform_role);

  const [createOpen, setCreateOpen] = useState(false);
  const [editingProduct, setEditingProduct] = useState<Product | null>(null);
  const [editLoadingId, setEditLoadingId] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [editError, setEditError] = useState<unknown>(null);

  const state = useMemo(
    () => parseOpsProductsParams(new URLSearchParams(searchKey)),
    [searchKey],
  );

  const resource = useConsumerResource(
    platformAdmin
      ? ''
      : `ops-products:${selectedStoreId ?? ''}:${state.status}:${state.categoryId}:${state.keyword}:${state.page}:${state.pageSize}:${state.sort}`,
    (signal) =>
      opsProductsApi.list(
        {
          status: state.status || undefined,
          category_id: state.categoryId || undefined,
          keyword: state.keyword || undefined,
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal },
      ),
  );

  const update = useCallback(
    (patch: Partial<OpsProductsUrlState>, options: { resetPage?: boolean } = {}) => {
      const next: OpsProductsUrlState = { ...state, ...patch };
      if (options.resetPage !== false && patch.page === undefined) next.page = 1;
      setSearchParams(buildOpsProductsParams(next));
    },
    [setSearchParams, state],
  );

  const resetFilters = useCallback(() => {
    setSearchParams(new URLSearchParams());
  }, [setSearchParams]);

  const handleEditClick = async (product: Product) => {
    if (!canWrite || !canEditProductStatus(product.status)) return;
    setEditError(null);
    setEditLoadingId(product.id);
    try {
      const detail = await opsProductsApi.get(product.id);
      setEditingProduct(detail);
    } catch (caught) {
      setEditError(caught);
    } finally {
      setEditLoadingId(null);
    }
  };

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入商品管理"
        description="商品管理属于店铺业务页面，平台管理员不能进入店铺商品操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载商品列表…" />;
  }

  if (resource.error && !resource.data) {
    if (isApiError(resource.error) && resource.error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看商品列表"
          description="当前账号没有访问该店铺商品的权限，或选择了未授权的店铺。"
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="商品列表加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const products = resource.data?.items ?? [];
  const total = resource.data?.total ?? 0;
  const hasFilters = Boolean(state.status || state.categoryId || state.keyword);

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="ops-products-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>商品管理</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示当前选中店铺的商品；STORE_ADMIN/OPS 可新建/编辑草稿、触发合规并提交审批提案，CS/APPROVER 只读，发布/改价/下架/回滚不在前端直接执行。
          </Typography.Paragraph>
        </div>
        <Space wrap>
          {!canWrite ? <Tag>只读</Tag> : null}
          {canWrite ? (
            <Button
              type="primary"
              data-testid="create-product-draft"
              onClick={() => setCreateOpen(true)}
            >
              新建商品草稿
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ops-products-notice" />
      ) : null}
      {editError ? (
        <Alert
          type="error"
          showIcon
          message="加载商品草稿失败"
          description={errorMessage(editError)}
          data-testid="product-edit-load-error"
        />
      ) : null}

      <Space wrap data-testid="ops-product-filters">
        <Select
          aria-label="筛选商品状态"
          value={state.status || ''}
          options={STATUS_OPTIONS}
          onChange={(status: ProductStatus | '') => update({ status })}
          style={{ minWidth: 150 }}
        />
        <Input
          key={`category-${state.categoryId}`}
          aria-label="类目 ID"
          data-testid="products-filter-category"
          placeholder="类目 ID（UUID）"
          defaultValue={state.categoryId}
          style={{ width: 210 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.categoryId) update({ categoryId: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.categoryId) update({ categoryId: value });
          }}
        />
        <Input
          key={`keyword-${state.keyword}`}
          aria-label="关键词"
          data-testid="products-filter-keyword"
          placeholder="搜索标题/品牌/SPU"
          defaultValue={state.keyword}
          style={{ width: 210 }}
          onBlur={(event) => {
            const value = event.target.value.trim();
            if (value !== state.keyword) update({ keyword: value });
          }}
          onPressEnter={(event) => {
            const value = (event.target as HTMLInputElement).value.trim();
            if (value !== state.keyword) update({ keyword: value });
          }}
        />
        <Select
          aria-label="排序方式"
          value={state.sort}
          options={[...PRODUCT_SORT_OPTIONS]}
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

      {products.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无商品"
          description={hasFilters ? '当前筛选条件下没有本店商品。' : '当前店铺暂无商品，可新建商品草稿。'}
          action={
            hasFilters ? (
              <Button type="primary" onClick={resetFilters}>
                清空筛选
              </Button>
            ) : canWrite ? (
              <Button type="primary" onClick={() => setCreateOpen(true)}>
                新建商品草稿
              </Button>
            ) : undefined
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {products.map((product) => (
            <Card key={product.id} size="small" data-testid={`ops-product-card-${product.id}`}>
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
                      color={productStatusColor(product.status)}
                      data-testid={`product-status-${product.id}`}
                    >
                      {productStatusLabel(product.status)}
                    </Tag>
                    <Tag
                      color={complianceStatusColor(product.compliance_status)}
                      data-testid={`product-compliance-status-${product.id}`}
                    >
                      合规：{complianceStatusLabel(product.compliance_status)}
                    </Tag>
                    {product.risk_level ? (
                      <Tag color={severityColor(product.risk_level)}>
                        风险：{severityLabel(product.risk_level)}
                      </Tag>
                    ) : null}
                    <Tag>版本：v{product.current_version_no}</Tag>
                    <Typography.Text strong>{product.title}</Typography.Text>
                  </Space>
                  <Space wrap size="middle">
                    <Typography.Text type="secondary">SPU：{product.spu_code}</Typography.Text>
                    {product.brand ? (
                      <Typography.Text type="secondary">品牌：{product.brand}</Typography.Text>
                    ) : null}
                    {product.category_id ? (
                      <Typography.Text type="secondary">
                        类目：{product.category_id}
                      </Typography.Text>
                    ) : null}
                    <Typography.Text>
                      最低价：
                      {product.min_price_cents == null
                        ? '—'
                        : formatPriceCents(product.min_price_cents)}
                    </Typography.Text>
                    {product.created_at ? (
                      <Typography.Text type="secondary">
                        创建时间：{formatDateTime(product.created_at)}
                      </Typography.Text>
                    ) : null}
                  </Space>
                </Space>
                <Space wrap align="start">
                  <Link to={`/ops/products/${product.id}`}>
                    <Button type="primary" data-testid={`view-ops-product-${product.id}`}>
                      查看详情
                    </Button>
                  </Link>
                  {canWrite && canEditProductStatus(product.status) ? (
                    <Button
                      data-testid={`edit-product-${product.id}`}
                      loading={editLoadingId === product.id}
                      disabled={editLoadingId !== null}
                      onClick={() => void handleEditClick(product)}
                    >
                      编辑草稿
                    </Button>
                  ) : null}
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
            showTotal={(count) => `共 ${count} 件商品`}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      ) : null}

      {createOpen ? (
        <ProductFormModal
          mode="create"
          onClose={() => setCreateOpen(false)}
          onSuccess={() => {
            setCreateOpen(false);
            setNotice('商品草稿已创建，已刷新列表；可进入详情继续编辑或触发合规检查。');
            resource.retry();
          }}
        />
      ) : null}

      {editingProduct ? (
        <ProductFormModal
          mode="edit"
          product={editingProduct}
          onClose={() => setEditingProduct(null)}
          onSuccess={() => {
            setEditingProduct(null);
            setNotice('商品草稿已保存并刷新列表，合规状态已按后端重置。');
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
