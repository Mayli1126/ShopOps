import { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  Popconfirm,
  Space,
  Tag,
  Typography,
} from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Cart, CartItem } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { useCartStore } from '@/stores/cartStore';
import { ProductImage } from '@/pages/mall/components/ProductImage';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  cartHasCrossStoreItems,
  formatPriceCents,
  formatSkuSpecs,
  isCartItemValid,
  selectedValidCartItems,
} from './consumerUtils';
import { ConsumerStoreSelector } from './components/ConsumerStoreSelector';
import { useConsumerResource } from './useConsumerResource';

function CartRow({
  item,
  pending,
  onQuantity,
  onSelected,
  onRemove,
}: {
  item: CartItem;
  pending: boolean;
  onQuantity: (item: CartItem, quantity: number) => void;
  onSelected: (item: CartItem, selected: boolean) => void;
  onRemove: (item: CartItem) => void;
}) {
  const valid = isCartItemValid(item);
  const title = item.title || `SKU ${item.sku_id}`;
  const specs = formatSkuSpecs(item.spec_json);
  const maxReached = typeof item.available === 'number' && item.available > 0 && item.quantity >= item.available;
  return (
    <Card size="small" data-testid={`cart-item-${item.id}`}>
      <div style={{ display: 'flex', gap: 16, flexWrap: 'wrap', alignItems: 'flex-start' }}>
        <Checkbox
          aria-label={`选中 ${title}`}
          checked={item.selected}
          disabled={pending || !valid}
          onChange={(event) => onSelected(item, event.target.checked)}
          data-testid={`select-${item.id}`}
        />
        <div style={{ width: 96 }}>
          <ProductImage src={item.image_url ?? undefined} alt={title} />
        </div>
        <Space direction="vertical" size="small" style={{ flex: 1, minWidth: 220 }}>
          <Typography.Text strong>{title}</Typography.Text>
          <Space wrap>
            {specs.map((spec) => (
              <Tag key={spec.label}>
                {spec.label}：{spec.value}
              </Tag>
            ))}
            <Tag>SKU：{item.sku_id}</Tag>
          </Space>
          <Space wrap>
            <Typography.Text>
              单价：{item.unit_price_cents == null ? '以后端为准' : formatPriceCents(item.unit_price_cents)}
            </Typography.Text>
            <Typography.Text>小计：{item.line_amount_cents == null ? '以后端为准' : formatPriceCents(item.line_amount_cents)}</Typography.Text>
            {typeof item.available === 'number' ? (
              <Typography.Text type={item.available > 0 ? 'secondary' : 'danger'}>
                可售：{item.available}
              </Typography.Text>
            ) : null}
          </Space>
          {!valid ? (
            <Alert
              type="warning"
              showIcon
              data-testid={`invalid-${item.id}`}
              message={item.invalid_reason || '商品已失效或库存不足'}
            />
          ) : null}
        </Space>
        <Space direction="vertical" align="end">
          <Space>
            <Button
              aria-label={`减少 ${title} 数量`}
              data-testid={`decrease-${item.id}`}
              disabled={pending || !valid || item.quantity <= 1}
              onClick={() => onQuantity(item, item.quantity - 1)}
            >
              -
            </Button>
            <Typography.Text data-testid={`quantity-${item.id}`}>{item.quantity}</Typography.Text>
            <Button
              aria-label={`增加 ${title} 数量`}
              data-testid={`increase-${item.id}`}
              disabled={pending || !valid || maxReached}
              onClick={() => onQuantity(item, item.quantity + 1)}
            >
              +
            </Button>
          </Space>
          <Popconfirm
            title="确认删除该商品？"
            okText="确认删除"
            cancelText="取消"
            disabled={pending}
            onConfirm={() => onRemove(item)}
          >
            <Button danger disabled={pending} data-testid={`remove-${item.id}`}>
              删除
            </Button>
          </Popconfirm>
        </Space>
      </div>
    </Card>
  );
}

export function CartPage() {
  usePageTitle('购物车 - ShopOps 商城', '查看当前店铺购物车并维护商品数量与选中状态。');
  const [searchParams, setSearchParams] = useSearchParams();
  const storeId = (searchParams.get('store_id') ?? '').trim();
  const setCartSummary = useCartStore((state) => state.setCartSummary);
  const setStoreId = useCartStore((state) => state.setStoreId);
  const [pendingItemId, setPendingItemId] = useState<string | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [actionSuccess, setActionSuccess] = useState<string | null>(null);

  const cartResource = useConsumerResource<Cart>(
    storeId ? `cart:${storeId}` : '',
    (signal) => consumerApi.getCart(storeId, { signal }),
  );
  const cart = cartResource.data;

  useEffect(() => {
    if (storeId) setStoreId(storeId);
  }, [setStoreId, storeId]);

  useEffect(() => {
    if (storeId && cart) setCartSummary(storeId, cart);
  }, [cart, setCartSummary, storeId]);

  const selectStore = (nextStoreId: string) => {
    const next = new URLSearchParams(searchParams);
    next.set('store_id', nextStoreId);
    setActionError(null);
    setActionSuccess(null);
    setSearchParams(next);
  };

  const updateItem = async (
    item: CartItem,
    patch: { quantity?: number; selected?: boolean },
    successText: string,
  ) => {
    if (pendingItemId) return;
    setPendingItemId(item.id);
    setActionError(null);
    setActionSuccess(null);
    try {
      await consumerApi.updateCartItem(item.id, patch);
      setActionSuccess(successText);
      cartResource.retry();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingItemId(null);
    }
  };

  const removeItem = async (item: CartItem) => {
    if (pendingItemId) return;
    setPendingItemId(item.id);
    setActionError(null);
    setActionSuccess(null);
    try {
      await consumerApi.removeCartItem(item.id);
      setActionSuccess('商品已从购物车删除');
      cartResource.retry();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingItemId(null);
    }
  };

  if (!storeId) {
    return (
      <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="cart-page">
        <Typography.Title level={2}>购物车</Typography.Title>
        <ConsumerStoreSelector value="" onChange={selectStore} />
      </Space>
    );
  }

  if (cartResource.loading && !cart) {
    return <StateView kind="loading" description="正在加载购物车…" />;
  }

  if (cartResource.error && !cart) {
    return (
      <StateView
        kind="error"
        title="购物车加载失败"
        description={errorMessage(cartResource.error)}
        error={cartResource.error instanceof Error ? cartResource.error : null}
        onRetry={cartResource.retry}
      />
    );
  }

  if (!cart) return <StateView kind="loading" description="正在加载购物车…" />;

  const items = cart.items ?? [];
  const selectedItems = selectedValidCartItems(cart);
  const crossStore = cartHasCrossStoreItems(cart, storeId);
  const canCheckout = selectedItems.length > 0 && !crossStore && !pendingItemId;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="cart-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <Typography.Title level={2}>购物车</Typography.Title>
        <Link to={`/checkout?store_id=${encodeURIComponent(storeId)}`}>
          <Button type="primary" disabled={!canCheckout} data-testid="cart-checkout">
            去结算
          </Button>
        </Link>
      </div>

      <Alert
        type="info"
        showIcon
        message={`当前店铺：${storeId}`}
        description="购物车按单店铺处理；切换店铺请从商城页面选择店铺后进入购物车。"
      />

      {actionSuccess ? (
        <Alert type="success" showIcon message={actionSuccess} data-testid="cart-action-success" />
      ) : null}
      {actionError ? (
        <Alert
          type="error"
          showIcon
          message="购物车操作失败"
          description={errorMessage(actionError)}
          data-testid="cart-action-error"
        />
      ) : null}
      {crossStore ? (
        <Alert
          type="error"
          showIcon
          message="购物车包含其他店铺商品，不能合并结算"
          description="请移除跨店商品后再结算。"
          data-testid="cart-cross-store"
        />
      ) : null}

      {items.length === 0 ? (
        <StateView
          kind="empty"
          title="购物车为空"
          description="当前店铺购物车还没有商品，去商城挑选商品吧。"
          action={
            <Link to="/">
              <Button type="primary">去逛逛</Button>
            </Link>
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {items.map((item) => (
            <CartRow
              key={item.id}
              item={item}
              pending={pendingItemId !== null}
              onQuantity={(row, quantity) =>
                void updateItem(row, { quantity }, '数量已更新')
              }
              onSelected={(row, selected) =>
                void updateItem(row, { selected }, selected ? '已选中商品' : '已取消选中')
              }
              onRemove={(row) => void removeItem(row)}
            />
          ))}
        </Space>
      )}

      {items.length > 0 ? (
        <Card size="small" title="金额汇总（以后端口径为准）">
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Typography.Text>
              商品合计：
              {cart.total_item_cents == null ? '以后端结算为准' : formatPriceCents(cart.total_item_cents)}
            </Typography.Text>
            <Typography.Text strong>
              已选商品金额：
              {cart.selected_amount_cents == null
                ? '以后端结算为准'
                : formatPriceCents(cart.selected_amount_cents)}
            </Typography.Text>
            <Typography.Text type="secondary">已选有效条目：{selectedItems.length} 项</Typography.Text>
          </Space>
        </Card>
      ) : null}
    </Space>
  );
}
