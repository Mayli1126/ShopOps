import { useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Divider, Space, Tag, Typography } from 'antd';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import {
  isProductNotFoundError,
  isProductOfflineError,
} from '@/api/catalog';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import { useAuthStore } from '@/auth/authStore';
import { useCartStore } from '@/stores/cartStore';
import type { MallProductSku } from '@/api/types';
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

  usePageTitle(
    product ? `${product.title} - ShopOps 商城` : '商品详情 - ShopOps 商城',
    product?.description ?? undefined,
  );

  useEffect(() => {
    setSelectedSkuId(undefined);
    setActiveImage(0);
  }, [product?.id]);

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

  return (
    <Space direction="vertical" size="large" style={{ width: '100%' }} data-testid="product-detail">
      <Link to="/">返回商城首页</Link>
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
            <Typography.Title level={2} style={{ marginBottom: 8 }}>
              {product.title}
            </Typography.Title>
            <Space wrap>
              {product.brand ? <Tag color="blue">{product.brand}</Tag> : null}
              <Tag>商品编号：{product.id}</Tag>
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
                loading={adding}
                disabled={adding}
                data-testid="add-to-cart"
                onClick={() => void handleAddToCart()}
              >
                加入购物车
              </Button>
              <Button disabled data-testid="buy-now-disabled">
                立即购买（待后续接入）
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
              <Button type="primary" disabled data-testid="add-to-cart">
                加入购物车
              </Button>
              <Button disabled data-testid="buy-now-disabled">
                立即购买（待后续接入）
              </Button>
            </Space>
          )}
          <Typography.Text type="secondary">
            加入购物车调用真实接口，价格与库存以服务端为准；立即购买暂未开放，本页不会伪造下单成功。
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
            <Button>秒杀活动入口（待 T15 接入）</Button>
          </Link>
          <Link to="/coupons">
            <Button>优惠券入口（待 T18 接入）</Button>
          </Link>
        </Space>
        <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
          秒杀与优惠券暂不展示商品级活动数据，避免伪造活动或优惠信息。
        </Typography.Paragraph>
      </Card>
    </Space>
  );
}
