import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Select,
  Space,
  Tag,
  Typography,
} from 'antd';
import { Link, useNavigate, useSearchParams } from 'react-router-dom';
import { consumerApi, type CheckoutPayload } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Address, Cart, CheckoutPreview } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { useCartStore } from '@/stores/cartStore';
import { ProductImage } from '@/pages/mall/components/ProductImage';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  formatPriceCents,
  formatSkuSpecs,
  selectedValidCartItems,
} from './consumerUtils';
import { ConsumerStoreSelector } from './components/ConsumerStoreSelector';
import { useConsumerResource } from './useConsumerResource';

export function CheckoutPage() {
  usePageTitle('结算 - ShopOps 商城', '确认收货地址与商品金额后提交订单。');
  const navigate = useNavigate();
  const [searchParams, setSearchParams] = useSearchParams();
  const storeId = (searchParams.get('store_id') ?? '').trim();
  const addressIdParam = (searchParams.get('address_id') ?? '').trim();
  const setCartSummary = useCartStore((state) => state.setCartSummary);
  const [selectedAddressId, setSelectedAddressId] = useState('');

  const cartResource = useConsumerResource<Cart>(
    storeId ? `checkout-cart:${storeId}` : '',
    (signal) => consumerApi.getCart(storeId, { signal }),
  );
  const addressesResource = useConsumerResource(
    storeId ? 'checkout-addresses' : '',
    (signal) => consumerApi.listAddresses({ page: 1, page_size: 100 }, { signal }),
  );

  const cart = cartResource.data;
  const addresses = useMemo<Address[]>(
    () => addressesResource.data?.items ?? [],
    [addressesResource.data],
  );
  const selectedItems = useMemo(() => selectedValidCartItems(cart), [cart]);
  const selectedIds = useMemo(() => selectedItems.map((item) => item.id), [selectedItems]);
  const selectedIdsKey = selectedIds.join(',');

  useEffect(() => {
    if (storeId && cart) setCartSummary(storeId, cart);
  }, [cart, setCartSummary, storeId]);

  useEffect(() => {
    if (!addresses.length) {
      setSelectedAddressId('');
      return;
    }
    if (addressIdParam && addresses.some((address) => address.id === addressIdParam)) {
      setSelectedAddressId(addressIdParam);
      return;
    }
    setSelectedAddressId((previous) => {
      if (previous && addresses.some((address) => address.id === previous)) return previous;
      return addresses.find((address) => address.is_default)?.id ?? addresses[0].id;
    });
  }, [addressIdParam, addresses]);

  const previewKey =
    storeId && selectedAddressId && selectedIdsKey
      ? `preview:${storeId}:${selectedAddressId}:${selectedIdsKey}`
      : '';
  const previewResource = useConsumerResource<CheckoutPreview>(previewKey, (signal) =>
    consumerApi.previewCheckout(
      {
        store_id: storeId,
        address_id: selectedAddressId,
        cart_item_ids: selectedIds,
      },
      { signal },
    ),
  );

  const payloadRef = useRef<CheckoutPayload | null>(null);
  const orderAction = useIdempotentAction(
    `order:create:${storeId}:${selectedAddressId}:${selectedIdsKey}`,
    async (idempotencyKey) => {
      if (!payloadRef.current) throw new Error('missing checkout payload');
      return consumerApi.createOrder(payloadRef.current, idempotencyKey);
    },
  );

  const selectStore = (nextStoreId: string) => {
    const next = new URLSearchParams(searchParams);
    next.set('store_id', nextStoreId);
    next.delete('address_id');
    setSearchParams(next);
  };

  const selectAddress = (nextAddressId: string) => {
    setSelectedAddressId(nextAddressId);
    const next = new URLSearchParams(searchParams);
    if (nextAddressId) next.set('address_id', nextAddressId);
    else next.delete('address_id');
    setSearchParams(next, { replace: true });
  };

  const submitOrder = async () => {
    if (!storeId || !selectedAddressId || !selectedIdsKey || !previewResource.data) return;
    if (orderAction.pending) return;
    payloadRef.current = {
      store_id: storeId,
      address_id: selectedAddressId,
      cart_item_ids: selectedIds,
    };
    const result = await orderAction.run();
    if (!result) return;
    try {
      await useCartStore.getState().refreshCart(storeId);
    } catch {
      // Order creation already succeeded; badge refresh failure must not misreport it.
    }
    navigate(`/orders/${result.id}`);
  };

  if (!storeId) {
    return (
      <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="checkout-page">
        <Typography.Title level={2}>结算</Typography.Title>
        <ConsumerStoreSelector value="" onChange={selectStore} />
      </Space>
    );
  }

  if (
    (cartResource.loading && !cart) ||
    (addressesResource.loading && !addressesResource.data)
  ) {
    return <StateView kind="loading" description="正在加载结算信息…" />;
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

  if (addressesResource.error && !addressesResource.data) {
    return (
      <StateView
        kind="error"
        title="收货地址加载失败"
        description={errorMessage(addressesResource.error)}
        error={addressesResource.error instanceof Error ? addressesResource.error : null}
        onRetry={addressesResource.retry}
      />
    );
  }

  if (addresses.length === 0) {
    return (
      <StateView
        kind="empty"
        title="还没有收货地址"
        description="提交订单前需要先新增一个收货地址。"
        action={
          <Link to="/addresses">
            <Button type="primary">去新增地址</Button>
          </Link>
        }
      />
    );
  }

  if (selectedItems.length === 0) {
    return (
      <StateView
        kind="empty"
        title="没有选中可结算的商品"
        description="请返回购物车勾选有效商品后再结算。"
        action={
          <Link to={`/cart?store_id=${encodeURIComponent(storeId)}`}>
            <Button type="primary">返回购物车</Button>
          </Link>
        }
      />
    );
  }

  const preview = previewResource.data;
  const previewLoading =
    Boolean(previewKey) && (previewResource.loading || (!preview && !previewResource.error));
  const previewInvalid = Boolean(preview?.items?.some((item) => !item.valid));
  const canSubmit =
    Boolean(preview) && !previewLoading && !previewInvalid && !orderAction.pending;

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="checkout-page">
      <Typography.Title level={2}>结算</Typography.Title>
      <Alert
        type="info"
        showIcon
        message={`当前店铺：${storeId}`}
        description="金额、优惠与运费全部以后端结算预览/订单返回为准，页面不自行计算应付金额。"
      />

      <Card
        title="收货地址"
        extra={<Link to="/addresses">管理地址</Link>}
        size="small"
      >
        <Space wrap>
          <Select
            aria-label="选择收货地址"
            data-testid="checkout-address-select"
            value={selectedAddressId || undefined}
            options={addresses.map((address) => ({
              value: address.id,
              label: `${address.recipient} ${address.phone} ${address.province}${address.city}${address.district ?? ''}${address.detail}`,
            }))}
            onChange={selectAddress}
            style={{ minWidth: 320 }}
          />
          {addresses.find((address) => address.id === selectedAddressId)?.is_default ? (
            <Tag color="blue">默认地址</Tag>
          ) : null}
        </Space>
      </Card>

      <Card title="结算商品" size="small">
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {selectedItems.map((item) => {
            const previewItem = preview?.items?.find((entry) => entry.cart_item_id === item.id);
            const specs = formatSkuSpecs(previewItem?.spec_json ?? item.spec_json);
            return (
              <div
                key={item.id}
                data-testid={`checkout-item-${item.id}`}
                style={{ display: 'flex', gap: 12, flexWrap: 'wrap', alignItems: 'center' }}
              >
                <div style={{ width: 72 }}>
                  <ProductImage
                    src={previewItem?.image_url ?? item.image_url ?? undefined}
                    alt={previewItem?.title ?? item.title ?? item.sku_id}
                  />
                </div>
                <Space direction="vertical" size={2} style={{ flex: 1, minWidth: 200 }}>
                  <Typography.Text strong>
                    {previewItem?.title ?? item.title ?? `SKU ${item.sku_id}`}
                  </Typography.Text>
                  <Space wrap>
                    {specs.map((spec) => (
                      <Tag key={spec.label}>
                        {spec.label}：{spec.value}
                      </Tag>
                    ))}
                  </Space>
                  {previewItem && !previewItem.valid ? (
                    <Typography.Text type="danger">
                      商品失效：{previewItem.invalid_reason || '请返回购物车处理'}
                    </Typography.Text>
                  ) : null}
                </Space>
                <Typography.Text>
                  单价：
                  {formatPriceCents(previewItem?.unit_price_cents ?? item.unit_price_cents)}
                </Typography.Text>
                <Typography.Text>数量：{previewItem?.quantity ?? item.quantity}</Typography.Text>
                <Typography.Text>
                  小计：
                  {formatPriceCents(previewItem?.line_amount_cents ?? item.line_amount_cents)}
                </Typography.Text>
              </div>
            );
          })}
        </Space>
      </Card>

      <Card title="优惠券" size="small">
        <Alert
          type="info"
          showIcon
          data-testid="coupon-placeholder"
          message="优惠券功能待 T18 接入"
          description="本页不选择优惠券、不发送 coupon_id，不伪造优惠抵扣。"
        />
      </Card>

      {previewLoading ? (
        <StateView kind="loading" description="正在计算结算金额…" />
      ) : null}
      {previewResource.error ? (
        <Alert
          type="error"
          showIcon
          data-testid="checkout-preview-error"
          message="结算预览失败"
          description={errorMessage(previewResource.error)}
          action={
            <Space>
              <Button size="small" onClick={previewResource.retry}>
                重试
              </Button>
              <Link to={`/cart?store_id=${encodeURIComponent(storeId)}`}>
                <Button size="small">返回购物车</Button>
              </Link>
            </Space>
          }
        />
      ) : null}

      {preview ? (
        <Card title="金额汇总（后端计算）" size="small">
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            <Typography.Text>商品金额：{formatPriceCents(preview.total_item_cents)}</Typography.Text>
            <Typography.Text>优惠金额：-{formatPriceCents(preview.discount_cents)}</Typography.Text>
            <Typography.Text>运费：{formatPriceCents(preview.freight_cents)}</Typography.Text>
            <Typography.Title level={4} style={{ margin: 0 }} data-testid="checkout-payable">
              应付金额：{formatPriceCents(preview.payable_cents)}
            </Typography.Title>
            {previewInvalid ? (
              <Alert
                type="warning"
                showIcon
                message="存在失效商品，无法提交订单"
                description="请返回购物车调整失效商品或库存不足的条目。"
              />
            ) : null}
          </Space>
        </Card>
      ) : null}

      {orderAction.error ? (
        <Alert
          type="error"
          showIcon
          data-testid="order-submit-error"
          message="提交订单失败"
          description={errorMessage(orderAction.error)}
        />
      ) : null}

      <Space wrap>
        <Button
          type="primary"
          size="large"
          data-testid="submit-order"
          loading={orderAction.pending}
          disabled={!canSubmit}
          onClick={() => void submitOrder()}
        >
          提交订单
        </Button>
        <Link to={`/cart?store_id=${encodeURIComponent(storeId)}`}>
          <Button size="large" disabled={orderAction.pending}>
            返回购物车
          </Button>
        </Link>
      </Space>
      <Typography.Text type="secondary">
        提交订单使用幂等键防重复提交；成功后将跳转订单详情，不在此页伪造支付成功。
      </Typography.Text>
    </Space>
  );
}
