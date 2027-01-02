import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  SearchOutlined,
  ShopOutlined,
  ShoppingCartOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Checkbox,
  Input,
  Popconfirm,
  Space,
  Typography,
} from 'antd';
import { Link, useSearchParams } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Cart, CartItem, MallStore } from '@/api/types';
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
  validCartQuantity,
} from './consumerUtils';

interface StoreCartGroup {
  storeId: string;
  storeName: string;
  cart: Cart;
}

function CartItemRow({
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
  const title = item.title || '未命名商品';
  const specs = formatSkuSpecs(item.spec_json);
  const maxReached =
    typeof item.available === 'number' && item.available > 0 && item.quantity >= item.available;
  const productHref = item.product_id ? `/products/${item.product_id}` : undefined;

  return (
    <div className="shopops-cart-item-row" data-testid={`cart-item-${item.id}`}>
      <Checkbox
        aria-label={`选中 ${title}`}
        checked={item.selected}
        disabled={pending || !valid}
        onChange={(event) => onSelected(item, event.target.checked)}
        data-testid={`select-${item.id}`}
      />

      {productHref ? (
        <Link to={productHref} className="shopops-cart-thumb" aria-label={`查看商品 ${title}`}>
          <ProductImage src={item.image_url ?? undefined} alt={title} />
        </Link>
      ) : (
        <div className="shopops-cart-thumb">
          <ProductImage src={item.image_url ?? undefined} alt={title} />
        </div>
      )}

      <div style={{ minWidth: 0 }}>
        {productHref ? (
          <Link
            to={productHref}
            style={{
              display: '-webkit-box',
              WebkitLineClamp: 2,
              WebkitBoxOrient: 'vertical',
              overflow: 'hidden',
              fontSize: 13.5,
              fontWeight: 500,
              color: '#0a0a0a',
              lineHeight: 1.45,
            }}
          >
            {title}
          </Link>
        ) : (
          <Typography.Text strong style={{ fontSize: 13.5 }}>{title}</Typography.Text>
        )}
        {typeof item.available === 'number' ? (
          <div style={{ marginTop: 6, fontSize: 11.5, color: item.available > 0 ? '#71717a' : '#dc2626' }}>
            {item.available > 0 ? `可售 ${item.available} 件` : '暂时缺货'}
          </div>
        ) : null}
        {!valid ? (
          <Alert
            type="warning"
            showIcon
            data-testid={`invalid-${item.id}`}
            message={item.invalid_reason || '商品已失效或库存不足'}
            style={{ marginTop: 8, paddingBlock: 4, paddingInline: 10 }}
          />
        ) : null}
      </div>

      <div style={{ fontSize: 12, color: '#71717a', lineHeight: 1.55 }}>
        {specs.length > 0 ? (
          specs.map((spec) => (
            <div key={spec.label}>
              {spec.label}：{spec.value}
            </div>
          ))
        ) : (
          <span>默认规格</span>
        )}
      </div>

      <div className="tabular-nums" style={{ fontSize: 13.5, color: '#0a0a0a' }}>
        <div style={{ fontWeight: 600 }}>
          {item.unit_price_cents == null ? '—' : formatPriceCents(item.unit_price_cents)}
        </div>
        {item.line_amount_cents != null && item.quantity > 1 ? (
          <div style={{ fontSize: 11.5, color: '#71717a', marginTop: 2 }}>
            小计 {formatPriceCents(item.line_amount_cents)}
          </div>
        ) : null}
      </div>

      <div className="shopops-cart-stepper">
        <button
          type="button"
          className="shopops-cart-stepper-btn"
          aria-label={`减少 ${title} 数量`}
          data-testid={`decrease-${item.id}`}
          disabled={pending || !valid || item.quantity <= 1}
          onClick={() => onQuantity(item, item.quantity - 1)}
        >
          −
        </button>
        <span className="shopops-cart-stepper-val" data-testid={`quantity-${item.id}`}>
          {item.quantity}
        </span>
        <button
          type="button"
          className="shopops-cart-stepper-btn"
          aria-label={`增加 ${title} 数量`}
          data-testid={`increase-${item.id}`}
          disabled={pending || !valid || maxReached}
          onClick={() => onQuantity(item, item.quantity + 1)}
        >
          +
        </button>
      </div>

      <div style={{ textAlign: 'right' }}>
        <Popconfirm
          title="确认删除该商品？"
          okText="确认删除"
          cancelText="取消"
          disabled={pending}
          onConfirm={() => onRemove(item)}
        >
          <Button
            type="text"
            size="small"
            disabled={pending}
            data-testid={`remove-${item.id}`}
            style={{ color: '#71717a', paddingInline: 4 }}
          >
            删除
          </Button>
        </Popconfirm>
      </div>
    </div>
  );
}

export function CartPage() {
  usePageTitle('购物车 - ShopOps 商城', '管理多店铺购物车商品、数量与结算明细。');
  const [searchParams, setSearchParams] = useSearchParams();
  const focusStoreId = (searchParams.get('store_id') ?? '').trim();
  const setCartSummary = useCartStore((state) => state.setCartSummary);
  const setStoreId = useCartStore((state) => state.setStoreId);

  const [groups, setGroups] = useState<StoreCartGroup[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<unknown>(null);
  const [reloadSeq, setReloadSeq] = useState(0);
  const [keyword, setKeyword] = useState('');
  const [pendingKey, setPendingKey] = useState<string | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [actionSuccess, setActionSuccess] = useState<string | null>(null);

  const reload = useCallback(() => setReloadSeq((n) => n + 1), []);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setError(null);

    const load = async () => {
      let stores: MallStore[] = [];
      try {
        const storePage = await catalogApi.listStores(
          { page: 1, page_size: 100 },
          { signal: controller.signal },
        );
        stores = storePage.items ?? [];
      } catch (caught) {
        if (!focusStoreId) throw caught;
      }

      const nameById = new Map(stores.map((s) => [s.id, s.name]));

      if (focusStoreId) {
        const cart = await consumerApi.getCart(focusStoreId, { signal: controller.signal });
        return [
          {
            storeId: focusStoreId,
            storeName: nameById.get(focusStoreId) ?? 'ShopOps 店铺',
            cart,
          },
        ];
      }

      if (stores.length === 0) return [];
      const fetched = await Promise.all(
        stores.map(async (store) => {
          const cart = await consumerApi.getCart(store.id, { signal: controller.signal });
          return { storeId: store.id, storeName: store.name, cart };
        }),
      );
      return fetched.filter((group) => (group.cart.items ?? []).length > 0);
    };

    load()
      .then((nextGroups) => {
        if (controller.signal.aborted) return;
        setGroups(nextGroups);
        setLoading(false);
        const primary = nextGroups[0];
        if (focusStoreId && primary) {
          setStoreId(focusStoreId);
          setCartSummary(focusStoreId, primary.cart);
        } else if (primary) {
          const totalValid = nextGroups.reduce((sum, g) => sum + validCartQuantity(g.cart), 0);
          useCartStore.setState({ storeId: primary.storeId, count: totalValid });
        } else {
          useCartStore.setState({ storeId: null, count: 0 });
        }
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setError(caught);
        setLoading(false);
      });

    return () => controller.abort();
  }, [focusStoreId, reloadSeq, setCartSummary, setStoreId]);

  const updateItem = async (
    item: CartItem,
    patch: { quantity?: number; selected?: boolean },
    successText: string,
  ) => {
    if (pendingKey) return;
    setPendingKey(item.id);
    setActionError(null);
    setActionSuccess(null);
    try {
      await consumerApi.updateCartItem(item.id, patch);
      setActionSuccess(successText);
      reload();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingKey(null);
    }
  };

  const removeItem = async (item: CartItem) => {
    if (pendingKey) return;
    setPendingKey(item.id);
    setActionError(null);
    setActionSuccess(null);
    try {
      await consumerApi.removeCartItem(item.id);
      setActionSuccess('商品已从购物车删除');
      reload();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingKey(null);
    }
  };

  const toggleItemsSelected = async (items: CartItem[], selected: boolean, label: string) => {
    if (pendingKey) return;
    const targets = items.filter((item) => isCartItemValid(item) && item.selected !== selected);
    if (targets.length === 0) return;
    setPendingKey('batch-select');
    setActionError(null);
    setActionSuccess(null);
    try {
      await Promise.all(targets.map((item) => consumerApi.updateCartItem(item.id, { selected })));
      setActionSuccess(label);
      reload();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingKey(null);
    }
  };

  const batchRemoveSelected = async (items: CartItem[]) => {
    if (pendingKey || items.length === 0) return;
    setPendingKey('batch-remove');
    setActionError(null);
    setActionSuccess(null);
    try {
      await Promise.all(items.map((item) => consumerApi.removeCartItem(item.id)));
      setActionSuccess(`已删除 ${items.length} 件商品`);
      reload();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingKey(null);
    }
  };

  const allItems = useMemo(
    () => groups.flatMap((group) => group.cart.items ?? []),
    [groups],
  );
  const allValidItems = useMemo(() => allItems.filter(isCartItemValid), [allItems]);
  const allSelectedValidItems = useMemo(
    () => allValidItems.filter((item) => item.selected),
    [allValidItems],
  );
  const allChecked =
    allValidItems.length > 0 && allSelectedValidItems.length === allValidItems.length;

  const trimmedKeyword = keyword.trim().toLowerCase();
  const visibleGroups = useMemo(() => {
    if (!trimmedKeyword) return groups;
    return groups
      .map((group) => ({
        ...group,
        cart: {
          ...group.cart,
          items: (group.cart.items ?? []).filter((item) => {
            const title = (item.title ?? '').toLowerCase();
            const specsText = formatSkuSpecs(item.spec_json)
              .map((s) => `${s.label}${s.value}`.toLowerCase())
              .join(' ');
            return (
              title.includes(trimmedKeyword) ||
              specsText.includes(trimmedKeyword) ||
              group.storeName.toLowerCase().includes(trimmedKeyword)
            );
          }),
        },
      }))
      .filter((group) => (group.cart.items ?? []).length > 0);
  }, [groups, trimmedKeyword]);

  const selectedStoreGroups = useMemo(
    () =>
      groups
        .map((group) => ({
          ...group,
          selectedItems: selectedValidCartItems(group.cart),
        }))
        .filter((group) => group.selectedItems.length > 0),
    [groups],
  );

  const singleSelectedGroup =
    selectedStoreGroups.length === 1 ? selectedStoreGroups[0] : null;
  const crossStoreConflictInCart = groups.some((g) =>
    cartHasCrossStoreItems(g.cart, g.storeId),
  );

  const selectedTotalCents = selectedStoreGroups.reduce((sum, group) => {
    if (group.cart.selected_amount_cents != null) return sum + group.cart.selected_amount_cents;
    const computed = group.selectedItems.reduce(
      (inner, item) => inner + (item.line_amount_cents ?? 0),
      0,
    );
    return sum + computed;
  }, 0);

  if (loading && groups.length === 0) {
    return <StateView kind="loading" description="正在加载购物车…" />;
  }

  if (error && groups.length === 0) {
    return (
      <StateView
        kind="error"
        title="购物车加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={reload}
      />
    );
  }

  const totalLineCount = allItems.length;
  const canSingleCheckout =
    Boolean(singleSelectedGroup) && !crossStoreConflictInCart && pendingKey === null;

  return (
    <div data-testid="cart-page">
      {actionSuccess ? (
        <Alert
          type="success"
          showIcon
          closable
          onClose={() => setActionSuccess(null)}
          message={actionSuccess}
          data-testid="cart-action-success"
          style={{ marginBottom: 14 }}
        />
      ) : null}
      {actionError ? (
        <Alert
          type="error"
          showIcon
          message="购物车操作失败"
          description={errorMessage(actionError)}
          data-testid="cart-action-error"
          style={{ marginBottom: 14 }}
        />
      ) : null}
      {crossStoreConflictInCart ? (
        <Alert
          type="error"
          showIcon
          message="购物车包含其他店铺商品，不能合并结算"
          description="请移除跨店商品后再结算。"
          data-testid="cart-cross-store"
          style={{ marginBottom: 14 }}
        />
      ) : null}

      <div className="shopops-cart-layout">
        {/* Left: Taobao-inspired multi-store grouped list */}
        <section>
          <div className="shopops-cart-tabs">
            <span className="shopops-cart-tab tabular-nums">
              全部商品（{totalLineCount}）
            </span>
            {focusStoreId ? (
              <Button
                type="link"
                size="small"
                onClick={() => {
                  const next = new URLSearchParams(searchParams);
                  next.delete('store_id');
                  setSearchParams(next);
                }}
                style={{ fontSize: 13, color: '#71717a', padding: 0 }}
              >
                查看全部店铺购物车
              </Button>
            ) : null}
          </div>

          {totalLineCount > 0 ? (
            <div className="shopops-cart-toolbar">
              <Space size={12} wrap>
                <Checkbox
                  checked={allChecked}
                  indeterminate={
                    allSelectedValidItems.length > 0 &&
                    allSelectedValidItems.length < allValidItems.length
                  }
                  disabled={pendingKey !== null || allValidItems.length === 0}
                  onChange={(event) =>
                    void toggleItemsSelected(
                      allValidItems,
                      event.target.checked,
                      event.target.checked ? '已全选有效商品' : '已取消全选',
                    )
                  }
                >
                  全选
                </Checkbox>
                <Popconfirm
                  title={`确认删除已选中的 ${allSelectedValidItems.length} 件商品？`}
                  okText="确认删除"
                  cancelText="取消"
                  disabled={pendingKey !== null || allSelectedValidItems.length === 0}
                  onConfirm={() => void batchRemoveSelected(allSelectedValidItems)}
                >
                  <Button
                    size="small"
                    disabled={pendingKey !== null || allSelectedValidItems.length === 0}
                  >
                    删除
                  </Button>
                </Popconfirm>
              </Space>

              <Input
                placeholder="搜索购物车内商品"
                value={keyword}
                onChange={(event) => setKeyword(event.target.value)}
                prefix={<SearchOutlined style={{ color: '#9ca3af' }} />}
                allowClear
                style={{ width: 220, borderRadius: 9999, background: '#fafafa' }}
              />
            </div>
          ) : null}

          {totalLineCount === 0 ? (
            <StateView
              kind="empty"
              title="购物车为空"
              description="还没有加入任何商品，去商城逛逛吧。"
              action={
                <Link to="/">
                  <Button type="primary" className="shopops-pill-btn">
                    去逛逛
                  </Button>
                </Link>
              }
            />
          ) : visibleGroups.length === 0 ? (
            <StateView
              kind="empty"
              title="未找到匹配商品"
              description="换个关键词试试，或清空搜索查看全部。"
              action={
                <Button onClick={() => setKeyword('')}>清空搜索</Button>
              }
            />
          ) : (
            visibleGroups.map((group) => {
              const groupItems = group.cart.items ?? [];
              const groupValid = groupItems.filter(isCartItemValid);
              const groupSelected = groupValid.filter((item) => item.selected);
              const groupChecked =
                groupValid.length > 0 && groupSelected.length === groupValid.length;

              return (
                <div
                  key={group.storeId}
                  className="shopops-cart-store-group"
                  data-testid={`cart-store-${group.storeId}`}
                >
                  <div className="shopops-cart-store-head">
                    <Space size={10}>
                      <Checkbox
                        aria-label={`全选 ${group.storeName}`}
                        checked={groupChecked}
                        indeterminate={
                          groupSelected.length > 0 && groupSelected.length < groupValid.length
                        }
                        disabled={pendingKey !== null || groupValid.length === 0}
                        onChange={(event) =>
                          void toggleItemsSelected(
                            groupValid,
                            event.target.checked,
                            event.target.checked
                              ? `已全选 ${group.storeName}`
                              : `已取消 ${group.storeName}`,
                          )
                        }
                      />
                      <Link
                        to={`/?store_id=${encodeURIComponent(group.storeId)}`}
                        className="shopops-cart-store-link"
                      >
                        <ShopOutlined style={{ fontSize: 14, color: '#52525b' }} />
                        <span>{group.storeName}</span>
                      </Link>
                    </Space>
                    <Typography.Text type="secondary" style={{ fontSize: 12 }} className="tabular-nums">
                      共 {groupItems.length} 项
                    </Typography.Text>
                  </div>

                  <div>
                    {groupItems.map((item) => (
                      <CartItemRow
                        key={item.id}
                        item={item}
                        pending={pendingKey !== null}
                        onQuantity={(row, quantity) =>
                          void updateItem(row, { quantity }, '数量已更新')
                        }
                        onSelected={(row, selected) =>
                          void updateItem(row, { selected }, selected ? '已选中商品' : '已取消选中')
                        }
                        onRemove={(row) => void removeItem(row)}
                      />
                    ))}
                  </div>
                </div>
              );
            })
          )}
        </section>

        {/* Right: Taobao-inspired sticky checkout summary */}
        <aside className="shopops-cart-summary" aria-label="结算明细">
          <div className="shopops-cart-summary-title">结算明细</div>

          {selectedStoreGroups.length === 0 ? (
            <div className="shopops-cart-summary-empty">
              <ShoppingCartOutlined style={{ fontSize: 40, color: '#d4d4d8', marginBottom: 10 }} />
              <div>选择商品查看实际支付价格</div>
            </div>
          ) : (
            <div>
              {selectedStoreGroups.map((group) => (
                <div key={group.storeId} className="shopops-cart-summary-line" style={{ gap: 12 }}>
                  <span style={{ flex: 1, minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    {group.storeName}（{group.selectedItems.length} 项）
                  </span>
                  <span style={{ color: '#0a0a0a', fontWeight: 500, flexShrink: 0 }}>
                    {group.cart.selected_amount_cents == null
                      ? '待核算'
                      : formatPriceCents(group.cart.selected_amount_cents)}
                  </span>
                </div>
              ))}
              {selectedStoreGroups.length > 1 ? (
                <Alert
                  type="info"
                  showIcon
                  style={{ marginTop: 10, marginBottom: 8, padding: '8px 10px', fontSize: 12 }}
                  message="当前选中跨多家店铺，请按单个店铺分别结算"
                />
              ) : null}
            </div>
          )}

          <div className="shopops-cart-summary-total">
            <span style={{ fontSize: 14, fontWeight: 600, color: '#0a0a0a' }}>合计</span>
            <span
              className="tabular-nums"
              style={{ fontSize: 22, fontWeight: 700, color: '#0a0a0a', letterSpacing: '-0.02em' }}
            >
              {selectedStoreGroups.length === 0 ? '¥0.00' : formatPriceCents(selectedTotalCents)}
            </span>
          </div>

          {selectedStoreGroups.length > 1 ? (
            <Space direction="vertical" size={8} style={{ width: '100%' }}>
              {selectedStoreGroups.map((group) => (
                <Link
                  key={group.storeId}
                  to={`/checkout?store_id=${encodeURIComponent(group.storeId)}`}
                  style={{ display: 'block' }}
                >
                  <Button block disabled={crossStoreConflictInCart}>
                    结算 {group.storeName}
                  </Button>
                </Link>
              ))}
            </Space>
          ) : (
            <Link
              to={
                singleSelectedGroup
                  ? `/checkout?store_id=${encodeURIComponent(singleSelectedGroup.storeId)}`
                  : '#'
              }
              style={{ display: 'block' }}
            >
              <Button
                type="primary"
                size="large"
                block
                disabled={!canSingleCheckout}
                data-testid="cart-checkout"
                style={{ height: 42, fontWeight: 600 }}
              >
                结算
              </Button>
            </Link>
          )}
        </aside>
      </div>
    </div>
  );
}
