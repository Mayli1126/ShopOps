import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  GiftOutlined,
  RightOutlined,
  SearchOutlined,
  ThunderboltOutlined,
} from '@ant-design/icons';
import { Button, Carousel, Space, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { catalogApi, isRequestAborted } from '@/api/catalog';
import { errorMessage } from '@/api/errors';
import type { MallCategory, MallProduct, MallStore } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { CatalogPagination } from './components/CatalogPagination';
import { ProductList } from './components/ProductList';
import { buildCategoryTree } from './catalogUtils';
import { useCatalogSearchParams } from './useCatalogSearchParams';
import { usePageTitle } from './usePageTitle';

function interleaveByStore(groups: MallProduct[][], limit: number): MallProduct[] {
  const result: MallProduct[] = [];
  const maxLen = Math.max(0, ...groups.map((g) => g.length));
  for (let i = 0; i < maxLen && result.length < limit; i += 1) {
    for (const group of groups) {
      if (i < group.length && result.length < limit) {
        result.push(group[i]);
      }
    }
  }
  return result;
}

export function MallHomePage() {
  const { state, update } = useCatalogSearchParams({ store: true });
  const [stores, setStores] = useState<MallStore[]>([]);
  const [categories, setCategories] = useState<MallCategory[]>([]);
  const [metaLoading, setMetaLoading] = useState(true);
  const [metaError, setMetaError] = useState<unknown>(null);
  const [metaReload, setMetaReload] = useState(0);

  const [products, setProducts] = useState<MallProduct[]>([]);
  const [total, setTotal] = useState(0);
  const [productsLoading, setProductsLoading] = useState(false);
  const [productsError, setProductsError] = useState<unknown>(null);
  const [productsReload, setProductsReload] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setMetaLoading(true);
    setMetaError(null);
    Promise.all([
      catalogApi.listStores({ page: 1, page_size: 100 }, { signal: controller.signal }),
      catalogApi.listCategories({ signal: controller.signal }),
    ])
      .then(([storePage, categoryPage]) => {
        if (controller.signal.aborted) return;
        setStores(storePage.items ?? []);
        setCategories(categoryPage.items ?? []);
        setMetaLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setMetaError(caught);
        setMetaLoading(false);
      });
    return () => controller.abort();
  }, [metaReload]);

  // Only scope to a single store when explicitly navigated via ?store_id=... (e.g. from a product detail "进店" button).
  const activeStore = useMemo(() => {
    if (!state.storeId) return undefined;
    return stores.find((store) => store.id === state.storeId);
  }, [state.storeId, stores]);

  const storeNotFound = Boolean(state.storeId) && stores.length > 0 && !activeStore;
  const storeNames = useMemo(() => {
    const map: Record<string, string> = {};
    for (const store of stores) {
      map[store.id] = store.name;
    }
    return map;
  }, [stores]);

  usePageTitle(
    activeStore ? `${activeStore.name} - ShopOps 商城` : 'ShopOps 商城',
    activeStore
      ? `浏览 ${activeStore.name} 的全部在架商品。`
      : '跨全站店铺精选推荐，点击商品查看所属店铺与详情。',
  );

  useEffect(() => {
    if (metaLoading || metaError || stores.length === 0 || storeNotFound) return;
    const controller = new AbortController();
    setProductsLoading(true);
    setProductsError(null);

    const load = async () => {
      if (activeStore) {
        const res = await catalogApi.listProducts(
          {
            store_id: activeStore.id,
            page: state.page,
            page_size: state.pageSize,
            sort: state.sort,
          },
          { signal: controller.signal },
        );
        return { items: res.items ?? [], total: res.total ?? 0 };
      }

      // Platform-wide recommendation mode: mix real in-stock products across active stores on page 1.
      if (state.page === 1 && stores.length > 1) {
        const perStore = Math.max(4, Math.ceil(state.pageSize / stores.length));
        const storePages = await Promise.all(
          stores.map((store) =>
            catalogApi.listProducts(
              {
                store_id: store.id,
                page: 1,
                page_size: perStore,
                sort: state.sort,
              },
              { signal: controller.signal },
            ),
          ),
        );
        const mixed = interleaveByStore(
          storePages.map((page) => page.items ?? []),
          state.pageSize,
        );
        const combinedTotal = storePages.reduce((sum, page) => sum + (page.total ?? 0), 0);
        return { items: mixed, total: combinedTotal };
      }

      const res = await catalogApi.listProducts(
        {
          page: state.page,
          page_size: state.pageSize,
          sort: state.sort,
        },
        { signal: controller.signal },
      );
      return { items: res.items ?? [], total: res.total ?? 0 };
    };

    load()
      .then((result) => {
        if (controller.signal.aborted) return;
        setProducts(result.items);
        setTotal(result.total);
        setProductsLoading(false);
      })
      .catch((caught) => {
        if (controller.signal.aborted || isRequestAborted(caught)) return;
        setProducts([]);
        setTotal(0);
        setProductsError(caught);
        setProductsLoading(false);
      });

    return () => controller.abort();
  }, [
    activeStore,
    metaError,
    metaLoading,
    productsReload,
    state.page,
    state.pageSize,
    state.sort,
    storeNotFound,
    stores,
  ]);

  const categoryTree = useMemo(() => buildCategoryTree(categories), [categories]);
  const retryMeta = useCallback(() => setMetaReload((value) => value + 1), []);
  const retryProducts = useCallback(() => setProductsReload((value) => value + 1), []);

  if (metaLoading) {
    return <StateView kind="loading" description="正在加载商城首页…" />;
  }

  if (metaError) {
    return (
      <StateView
        kind="error"
        title="商城首页加载失败"
        description={errorMessage(metaError)}
        error={metaError instanceof Error ? metaError : null}
        onRetry={retryMeta}
      />
    );
  }

  if (stores.length === 0) {
    return (
      <StateView
        kind="empty"
        title="暂无可浏览店铺"
        description="当前没有已启用的店铺，暂时无法浏览商品。"
      />
    );
  }

  if (storeNotFound) {
    return (
      <StateView
        kind="empty"
        title="店铺不存在或不可浏览"
        description="链接中的店铺不存在或已下架，请返回全站推荐继续逛逛。"
        action={
          <Button type="primary" onClick={() => update({ storeId: '' })}>
            返回全站推荐
          </Button>
        }
      />
    );
  }

  // Dedicated single-store view when entering via "进店逛逛" (?store_id=...)
  if (activeStore) {
    return (
      <Space direction="vertical" size={32} style={{ width: '100%' }} data-testid="mall-store-view">
        <section className="shopops-store-banner" aria-label="当前店铺">
          <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
            <span className="shopops-store-avatar" aria-hidden>
              {activeStore.name.slice(-2)}
            </span>
            <div>
              <div style={{ fontSize: 11, letterSpacing: '0.1em', color: '#71717a', textTransform: 'uppercase' }}>
                ShopOps 认证店铺
              </div>
              <h1 style={{ margin: '2px 0 0', fontSize: 22, fontWeight: 700, color: '#0a0a0a', letterSpacing: '-0.02em' }}>
                {activeStore.name}
              </h1>
            </div>
          </div>
          <Space wrap size={10}>
            <Link to={`/flash-sales?store_id=${encodeURIComponent(activeStore.id)}`}>
              <Button className="shopops-pill-btn">本店秒杀</Button>
            </Link>
            <Link to={`/coupons?store_id=${encodeURIComponent(activeStore.id)}`}>
              <Button className="shopops-pill-btn">本店优惠券</Button>
            </Link>
            <Button type="text" onClick={() => update({ storeId: '' })}>
              ← 返回全站推荐
            </Button>
          </Space>
        </section>

        <section aria-labelledby="store-products-heading">
          <div className="shopops-section-header">
            <h2 id="store-products-heading" className="shopops-section-title">
              全部在架商品
            </h2>
            <span style={{ fontSize: 12.5, color: '#71717a' }} className="tabular-nums">
              共 {total} 件
            </span>
          </div>
          <ProductList
            products={products}
            loading={productsLoading}
            error={productsError}
            onRetry={retryProducts}
            emptyTitle="该店铺暂无已上架商品"
            emptyDescription="返回全站推荐查看更多好物。"
          />
          <div style={{ marginTop: 28, display: 'flex', justifyContent: 'flex-end' }}>
            <CatalogPagination
              page={state.page}
              pageSize={state.pageSize}
              total={total}
              onChange={(page) => update({ page }, { resetPage: false })}
            />
          </div>
        </section>
      </Space>
    );
  }

  // Default marketplace homepage: JD-inspired 3-column top + cross-store "为你推荐" feed
  return (
    <Space direction="vertical" size={44} style={{ width: '100%' }} data-testid="mall-home">
      <section className="shopops-market-top" aria-label="商城精选导览">
        {/* Left: compact vertical category sidebar */}
        <aside className="shopops-market-sidebar" data-testid="category-tree" aria-labelledby="home-category-heading">
          <div className="shopops-market-sidebar-title" id="home-category-heading">
            全部分类
          </div>
          {categoryTree.length === 0 ? (
            <Typography.Text type="secondary" style={{ fontSize: 12, padding: '8px 12px' }}>
              暂无可浏览类目
            </Typography.Text>
          ) : (
            <ul className="shopops-market-cat-list">
              {categoryTree.map((root) => (
                <li key={root.id} className="shopops-market-cat-item">
                  <div className="shopops-market-cat-row">
                    <Link
                      to={`/category/${root.id}`}
                      data-testid={`category-link-${root.id}`}
                      className="shopops-market-cat-root"
                    >
                      {root.name}
                    </Link>
                    <RightOutlined style={{ fontSize: 10, color: '#a1a1aa' }} />
                  </div>
                  {root.children.length > 0 ? (
                    <div className="shopops-market-cat-sub">
                      {root.children.map((child) => (
                        <Link
                          key={child.id}
                          to={`/category/${child.id}`}
                          data-testid={`category-link-${child.id}`}
                          className="shopops-market-cat-child"
                        >
                          {child.name}
                        </Link>
                      ))}
                    </div>
                  ) : null}
                </li>
              ))}
            </ul>
          )}
        </aside>

        {/* Center: 3-slide editorial carousel */}
        <div className="shopops-market-carousel-wrap" data-testid="home-carousel">
          <Carousel autoplay autoplaySpeed={4500} arrows dots className="shopops-market-carousel">
            <div>
              <div className="shopops-market-hero">
                <div className="shopops-market-hero-copy">
                  <div className="shopops-mall-hero-eyebrow">ShopOps 精选商城</div>
                  <h1 className="shopops-market-hero-title">
                    器物有度，
                    <br />
                    日常有序。
                  </h1>
                  <p className="shopops-market-hero-subtitle">
                    汇集全站优质店铺商品，点击任意商品查看所属店铺与规格详情。
                  </p>
                  <Space wrap size={10}>
                    <Link to="/search">
                      <Button type="primary" className="shopops-pill-btn">
                        搜索商品
                      </Button>
                    </Link>
                    <a href="#home-products-heading">
                      <Button className="shopops-pill-btn" style={{ background: '#ffffff' }}>
                        逛为你推荐
                      </Button>
                    </a>
                  </Space>
                </div>
                <div className="shopops-market-hero-media">
                  <img
                    src="/images/hero-studio.jpg"
                    alt="ShopOps 精选极简生活与数码器物"
                  />
                </div>
              </div>
            </div>

            <div>
              <div
                className="shopops-market-hero"
                style={{ background: '#0a0a0a', color: '#ffffff' }}
              >
                <div className="shopops-market-hero-copy">
                  <div className="shopops-mall-hero-eyebrow" style={{ color: '#a1a1aa' }}>
                    Flash Sales · 实时场次
                  </div>
                  <h2 className="shopops-market-hero-title" style={{ color: '#ffffff' }}>
                    限时秒杀，
                    <br />
                    好物直达。
                  </h2>
                  <p className="shopops-market-hero-subtitle" style={{ color: '#d4d4d8' }}>
                    自动汇总全站正在进行与即将开抢的店铺活动，实时库存以后端为准。
                  </p>
                  <Space wrap size={10}>
                    <Link to="/flash-sales">
                      <Button
                        className="shopops-pill-btn"
                        style={{ background: '#ffffff', color: '#0a0a0a', borderColor: '#ffffff' }}
                      >
                        进入秒杀专场
                      </Button>
                    </Link>
                  </Space>
                </div>
                <div
                  className="shopops-market-hero-media"
                  style={{
                    background: '#141416',
                    border: '1px solid #27272a',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center',
                  }}
                >
                  <svg
                    viewBox="0 0 240 240"
                    width="180"
                    height="180"
                    aria-hidden
                    style={{ opacity: 0.9 }}
                  >
                    <circle cx="120" cy="120" r="88" fill="none" stroke="#3f3f46" strokeWidth="1.5" />
                    <circle cx="120" cy="120" r="70" fill="none" stroke="#27272a" strokeWidth="1" strokeDasharray="3 6" />
                    <line x1="120" y1="36" x2="120" y2="48" stroke="#fafafa" strokeWidth="2" />
                    <line x1="204" y1="120" x2="192" y2="120" stroke="#71717a" strokeWidth="1.5" />
                    <line x1="120" y1="204" x2="120" y2="192" stroke="#71717a" strokeWidth="1.5" />
                    <line x1="36" y1="120" x2="48" y2="120" stroke="#71717a" strokeWidth="1.5" />
                    <line x1="120" y1="120" x2="120" y2="66" stroke="#fafafa" strokeWidth="3" strokeLinecap="round" />
                    <line x1="120" y1="120" x2="158" y2="142" stroke="#d4d4d8" strokeWidth="2" strokeLinecap="round" />
                    <circle cx="120" cy="120" r="5" fill="#fafafa" />
                  </svg>
                </div>
              </div>
            </div>

            <div>
              <div className="shopops-market-hero">
                <div className="shopops-market-hero-copy">
                  <div className="shopops-mall-hero-eyebrow">Coupons · 优惠券中心</div>
                  <h2 className="shopops-market-hero-title">
                    先领好券，
                    <br />
                    从容下单。
                  </h2>
                  <p className="shopops-market-hero-subtitle">
                    一站查看全站有券店铺，领券资格与核销门槛实时校验。
                  </p>
                  <Space wrap size={10}>
                    <Link to="/coupons">
                      <Button type="primary" className="shopops-pill-btn">
                        前往领券中心
                      </Button>
                    </Link>
                  </Space>
                </div>
                <div className="shopops-market-hero-media">
                  <img
                    src="/images/hero-coupons.jpg"
                    alt="ShopOps 优惠券中心极简静物"
                  />
                </div>
              </div>
            </div>
          </Carousel>
        </div>

        {/* Right: compact quick-channel tiles mapped strictly to real features */}
        <aside className="shopops-market-channels" aria-label="快捷频道">
          <Link to="/flash-sales" className="shopops-channel-tile is-primary">
            <div>
              <div className="shopops-channel-title">限时秒杀</div>
              <div className="shopops-channel-desc">实时在售特惠场次</div>
            </div>
            <ThunderboltOutlined className="shopops-channel-icon" />
          </Link>
          <Link to="/coupons" className="shopops-channel-tile">
            <div>
              <div className="shopops-channel-title">优惠券</div>
              <div className="shopops-channel-desc">先领券再下单</div>
            </div>
            <GiftOutlined className="shopops-channel-icon" />
          </Link>
          <Link to="/search" className="shopops-channel-tile">
            <div>
              <div className="shopops-channel-title">全站搜好物</div>
              <div className="shopops-channel-desc">按类目与关键词筛选</div>
            </div>
            <SearchOutlined className="shopops-channel-icon" />
          </Link>
        </aside>
      </section>

      <section aria-labelledby="home-products-heading">
        <div className="shopops-section-header">
          <div style={{ display: 'flex', alignItems: 'baseline', gap: 12, flexWrap: 'wrap' }}>
            <h2 id="home-products-heading" className="shopops-section-title">
              为你推荐
            </h2>
            <span style={{ fontSize: 12.5, color: '#71717a' }} className="tabular-nums">
              跨 {stores.length} 家店铺实时精选 · 共 {total} 件在架商品
            </span>
          </div>
          <Link to="/search" style={{ fontSize: 12.5, color: '#71717a' }}>
            浏览全部 →
          </Link>
        </div>
        <ProductList
          products={products}
          loading={productsLoading}
          error={productsError}
          onRetry={retryProducts}
          storeNames={storeNames}
          emptyTitle="暂无已上架商品"
          emptyDescription="请稍后再试。"
        />
        <div style={{ marginTop: 28, display: 'flex', justifyContent: 'flex-end' }}>
          <CatalogPagination
            page={state.page}
            pageSize={state.pageSize}
            total={total}
            onChange={(page) => update({ page }, { resetPage: false })}
          />
        </div>
      </section>
    </Space>
  );
}
