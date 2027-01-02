import { useEffect, useMemo, useState } from 'react';
import { CustomerServiceOutlined, ShopOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Divider, Space, Tag, Typography } from 'antd';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import {
  catalogApi,
  isProductNotFoundError,
  isProductOfflineError,
} from '@/api/catalog';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import { useAuthStore } from '@/auth/authStore';
import { CustomerServiceDrawer } from '@/components/support/CustomerServiceDrawer';
import { useCartStore } from '@/stores/cartStore';
import type { MallProductSku, MallStore } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { ProductImage } from './components/ProductImage';
import { ProductPrice } from './components/ProductPrice';
import {
  formatSkuSpecs,
  isProductOnline,
  isSkuPurchasable,
} from './catalogUtils';
import { useMallProductDetail } from './useMallData';
import { usePageTitle } from './usePageTitle';

function StockTag({ sku }: { sku?: MallProductSku }) {
  if (!sku || !isSkuPurchasable(sku)) {
    return <Tag color="red" data-testid="sku-stock-tag">暂时缺货</Tag>;
  }
  return (
    <Tag color="green" data-testid="sku-stock-tag">
      有货（可售 {sku.available}）
    </Tag>
  );
}

export function ProductDetailPage() {
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const location = useLocation();
  const authStatus = useAuthStore((state) => state.status);
  const resource = useMallProductDetail(id);
  const product = resource.data;
  const [selectedSkuId, setSelectedSkuId] = useState<string | undefined>();
  const [activeImage, setActiveImage] = useState(0);
  const [adding, setAdding] = useState(false);
  const [cartSuccess, setCartSuccess] = useState<string | null>(null);
  const [cartError, setCartError] = useState<unknown>(null);
  const [storeInfo, setStoreInfo] = useState<MallStore | null>(null);
  const [csDrawerOpen, setCsDrawerOpen] = useState(false);

  const handleOpenCustomerService = () => {
    if (authStatus !== 'authenticated') {
      const next = `${location.pathname}${location.search}`;
      navigate(`/login?next=${encodeURIComponent(next)}`);
      return;
    }
    setCsDrawerOpen(true);
  };

  usePageTitle(
    product ? `${product.title} - ShopOps 商城` : '商品详情 - ShopOps 商城',
    product?.description ?? undefined,
  );

  useEffect(() => {
    setSelectedSkuId(undefined);
    setActiveImage(0);
  }, [product?.id]);

  useEffect(() => {
    if (!product?.store_id) {
      setStoreInfo(null);
      return;
    }
    const controller = new AbortController();
    Promise.resolve(catalogApi.listStores({ page: 1, page_size: 100 }, { signal: controller.signal }))
      .then((res) => {
        if (controller.signal.aborted) return;
        const found = res?.items?.find((item) => item.id === product.store_id) ?? null;
        setStoreInfo(found);
      })
      .catch(() => {
        if (!controller.signal.aborted) setStoreInfo(null);
      });
    return () => controller.abort();
  }, [product?.store_id]);

  const skus = product?.skus ?? [];
  const selectedSku = useMemo(() => {
    if (!product) return undefined;
    return (
      skus.find((sku) => sku.id === selectedSkuId) ??
      skus.find(isSkuPurchasable) ??
      skus[0]
    );
  }, [product, selectedSkuId, skus]);
  const purchasable = selectedSku ? isSkuPurchasable(selectedSku) : false;

  const handleAddToCart = async () => {
    if (!product || !selectedSku || !purchasable || adding) return;
    if (authStatus !== 'authenticated') {
      const next = `${location.pathname}${location.search}`;
      navigate(`/login?next=${encodeURIComponent(next)}`);
      return;
    }
    setAdding(true);
    setCartError(null);
    setCartSuccess(null);
    try {
      await consumerApi.addCartItem({
        store_id: product.store_id,
        sku_id: selectedSku.id,
        quantity: 1,
      });
      setCartSuccess('已加入购物车');
      try {
        await useCartStore.getState().refreshCart(product.store_id);
      } catch {
        // Add succeeded; badge refresh failure must not be reported as add failure.
      }
    } catch (caught) {
      setCartError(caught);
    } finally {
      setAdding(false);
    }
  };

  if (resource.loading) {
    return <StateView kind="loading" description="正在加载商品详情…" />;
  }

  if (isProductOfflineError(resource.error)) {
    return (
      <StateView
        kind="disabled"
        title="商品已下架"
        description="该商品已下架或已删除，暂不可购买。"
        action={
          <Link to="/">
            <Button type="primary">返回商城首页</Button>
          </Link>
        }
      />
    );
  }

  if (isProductNotFoundError(resource.error)) {
    return (
      <StateView
        kind="not-found"
        title="商品不存在"
        description="商品不存在或对当前账号不可见。"
        action={
          <Link to="/">
            <Button type="primary">返回商城首页</Button>
          </Link>
        }
      />
    );
  }

  if (resource.error) {
    return (
      <StateView
        kind="error"
        title="商品详情加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  if (!product) {
    return (
      <StateView
        kind="not-found"
        title="商品不存在"
        description="未找到可展示的商品。"
        action={
          <Link to="/">
            <Button type="primary">返回商城首页</Button>
          </Link>
        }
      />
    );
  }

  if (!isProductOnline(product)) {
    return (
      <StateView
        kind="disabled"
        title="商品已下架或不可售"
        description="当前商品不是已上架状态，暂不可购买。"
        action={
          <Link to="/">
            <Button type="primary">返回商城首页</Button>
          </Link>
        }
      />
    );
  }

  const images = product.images_json?.filter((item) => Boolean(item)) ?? [];
  const currentImage = images[activeImage] ?? images[0];
  const specs = selectedSku ? formatSkuSpecs(selectedSku.spec_json) : [];
  const sellingPoints = product.selling_points_json ?? [];

  const storeDisplayName = storeInfo?.name ?? 'ShopOps 店铺';

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }} data-testid="product-detail">
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 8 }}>
        <Link to="/" style={{ fontSize: 13, color: '#71717a' }}>
          ← 返回全站推荐
        </Link>
      </div>

      {/* Tmall-inspired store header bar: store context appears inside the product detail page */}
      <section className="shopops-store-banner" aria-label="商品所属店铺" data-testid="product-store-bar">
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <span className="shopops-store-avatar" aria-hidden>
            <ShopOutlined style={{ fontSize: 16 }} />
          </span>
          <div>
            <div style={{ fontSize: 14, fontWeight: 600, color: '#0a0a0a' }}>
              {storeDisplayName}
            </div>
            <div style={{ fontSize: 11.5, color: '#71717a' }}>
              ShopOps 认证店铺 · 正品保障
            </div>
          </div>
        </div>
        <Space size={8} wrap>
          <Button
            className="shopops-pill-btn"
            icon={<CustomerServiceOutlined />}
            data-testid="contact-customer-service"
            onClick={handleOpenCustomerService}
          >
            联系客服
          </Button>
          <Link to={`/?store_id=${encodeURIComponent(product.store_id)}`} data-testid="enter-store-link">
            <Button className="shopops-pill-btn" icon={<ShopOutlined />}>
              进店逛逛
            </Button>
          </Link>
        </Space>
      </section>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(300px, 1fr))',
          gap: 24,
        }}
      >
        <Card>
          <ProductImage src={currentImage} alt={product.title} />
          {images.length > 1 ? (
            <Space wrap style={{ marginTop: 12 }}>
              {images.map((image, index) => (
                <Button
                  key={`${image}-${index}`}
                  size="small"
                  type={index === activeImage ? 'primary' : 'default'}
                  aria-label={`查看图片 ${index + 1}`}
                  onClick={() => setActiveImage(index)}
                >
                  图片 {index + 1}
                </Button>
              ))}
            </Space>
          ) : null}
        </Card>

        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <div>
            <Typography.Title level={2} style={{ marginBottom: 8, letterSpacing: '-0.02em' }}>
              {product.title}
            </Typography.Title>
            <Space wrap>
              {product.brand ? (
                <Tag style={{ background: '#f4f4f5', borderColor: '#e4e4e7', color: '#27272a' }}>
                  {product.brand}
                </Tag>
              ) : null}
            </Space>
          </div>

          <Space direction="vertical" size="small">
            <ProductPrice
              cents={selectedSku?.price_cents ?? product.min_price_cents}
              suffix={selectedSku ? '' : ' 起'}
            />
            <StockTag sku={selectedSku} />
          </Space>

          {skus.length > 0 ? (
            <div data-testid="sku-selector">
              <Typography.Text strong>选择规格</Typography.Text>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, marginTop: 8 }}>
                {skus.map((sku) => {
                  const available = isSkuPurchasable(sku);
                  return (
                    <Button
                      key={sku.id}
                      type={selectedSku?.id === sku.id ? 'primary' : 'default'}
                      disabled={!available}
                      data-testid={`sku-option-${sku.id}`}
                      onClick={() => setSelectedSkuId(sku.id)}
                    >
                      {sku.sku_code}
                      {available ? '' : '（缺货）'}
                    </Button>
                  );
                })}
              </div>
              {specs.length > 0 ? (
                <Space wrap style={{ marginTop: 12 }}>
                  {specs.map((spec) => (
                    <Tag key={spec.label}>
                      {spec.label}：{spec.value}
                    </Tag>
                  ))}
                </Space>
              ) : null}
            </div>
          ) : (
            <Alert type="warning" showIcon message="该商品暂无可选规格" />
          )}

          {cartSuccess ? (
            <Alert
              type="success"
              showIcon
              data-testid="add-to-cart-success"
              message={cartSuccess}
              action={
                <Link to={`/cart?store_id=${encodeURIComponent(product.store_id)}`}>
                  <Button size="small">去购物车</Button>
                </Link>
              }
            />
          ) : null}
          {cartError ? (
            <Alert
              type="error"
              showIcon
              data-testid="add-to-cart-error"
              message="加入购物车失败"
              description={errorMessage(cartError)}
            />
          ) : null}

          {selectedSku && purchasable ? (
            <Space wrap>
              <Button
                type="primary"
                size="large"
                className="shopops-pill-btn"
                loading={adding}
                disabled={adding}
                data-testid="add-to-cart"
                onClick={() => void handleAddToCart()}
                style={{ minWidth: 168 }}
              >
                加入购物车
              </Button>
            </Space>
          ) : (
            <Space direction="vertical" size="small">
              <Alert
                type="warning"
                showIcon
                message="当前规格暂时缺货"
                description="请选择其他有货规格，或稍后再来查看。"
              />
              <Button
                type="primary"
                size="large"
                className="shopops-pill-btn"
                disabled
                data-testid="add-to-cart"
                style={{ minWidth: 168 }}
              >
                加入购物车
              </Button>
            </Space>
          )}
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            商品价格与实时库存以服务端核算为准。
          </Typography.Text>
        </Space>
      </div>

      <Card title="商品描述">
        {product.description ? (
          <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>
            {product.description}
          </Typography.Paragraph>
        ) : (
          <Typography.Text type="secondary">暂无商品描述</Typography.Text>
        )}
        <Divider />
        <Typography.Text strong>商品卖点</Typography.Text>
        {sellingPoints.length > 0 ? (
          <ul>
            {sellingPoints.map((point, index) => (
              <li key={`${point}-${index}`}>{point}</li>
            ))}
          </ul>
        ) : (
          <Typography.Paragraph type="secondary">暂无商品卖点</Typography.Paragraph>
        )}
      </Card>

      <Card title="活动入口">
        <Space wrap>
          <Link to="/flash-sales">
            <Button>查看秒杀活动</Button>
          </Link>
          <Link to="/coupons">
            <Button>查看优惠券</Button>
          </Link>
        </Space>
        <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
          商品级秒杀与优惠以后端活动页返回为准，不在本页伪造活动或优惠信息。
        </Typography.Paragraph>
      </Card>

      {authStatus === 'authenticated' ? (
        <CustomerServiceDrawer
          open={csDrawerOpen}
          onClose={() => setCsDrawerOpen(false)}
          storeId={product.store_id}
          storeName={storeDisplayName}
          productId={product.id}
          productTitle={product.title}
        />
      ) : null}
    </Space>
  );
}
