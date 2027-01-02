import { useEffect, useState, type FormEvent } from 'react';
import { SearchOutlined } from '@ant-design/icons';
import { Badge, Button, Input, Layout, Space, Typography } from 'antd';
import { Link, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { UserMenu } from '@/components/layout/UserMenu';
import { useCartStore } from '@/stores/cartStore';

const { Header, Content, Footer } = Layout;

export function MallLayout() {
  const status = useAuthStore((state) => state.status);
  const location = useLocation();
  const navigate = useNavigate();
  const [keyword, setKeyword] = useState('');
  const urlStoreId = (new URLSearchParams(location.search).get('store_id') ?? '').trim();
  const cartStoreId = useCartStore((state) => state.storeId);
  const cartCount = useCartStore((state) => state.count);
  const clearCart = useCartStore((state) => state.clearCart);
  const refreshCart = useCartStore((state) => state.refreshCart);
  const refreshAllCarts = useCartStore((state) => state.refreshAllCarts);
  const effectiveStoreId = urlStoreId || cartStoreId;
  const cartHref = urlStoreId ? `/cart?store_id=${encodeURIComponent(urlStoreId)}` : '/cart';

  useEffect(() => {
    if (status !== 'authenticated') {
      clearCart();
      return;
    }
    if (urlStoreId) {
      void refreshCart(urlStoreId).catch(() => undefined);
    } else {
      void refreshAllCarts().catch(() => undefined);
    }
  }, [clearCart, refreshAllCarts, refreshCart, status, urlStoreId]);

  const handleSearch = (event: FormEvent) => {
    event.preventDefault();
    const trimmed = keyword.trim();
    navigate(trimmed ? `/search?keyword=${encodeURIComponent(trimmed)}` : '/search');
  };

  const isNavActive = (path: string) =>
    path === '/' ? location.pathname === '/' : location.pathname === path || location.pathname.startsWith(`${path}/`);

  return (
    <Layout style={{ minHeight: '100vh', background: '#ffffff' }}>
      <Header
        style={{
          position: 'sticky',
          top: 0,
          zIndex: 40,
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 16,
          background: 'rgba(255, 255, 255, 0.94)',
          backdropFilter: 'blur(8px)',
          borderBottom: '1px solid #e4e4e7',
          paddingInline: 28,
          flexWrap: 'wrap',
          height: 'auto',
          minHeight: 60,
          paddingBlock: 8,
        }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 28, flexWrap: 'wrap' }}>
          <Link to="/" style={{ display: 'inline-flex', alignItems: 'center', gap: 9, flexShrink: 0 }}>
            <span className="shopops-brand-mark">SO</span>
            <span style={{ fontSize: 16, fontWeight: 700, letterSpacing: '-0.02em', color: '#0a0a0a' }}>
              ShopOps
            </span>
          </Link>
          <nav aria-label="商城主导航" style={{ display: 'flex', alignItems: 'center', gap: 20, flexWrap: 'wrap' }}>
            <Link to="/" className={`shopops-mall-nav-link${isNavActive('/') ? ' is-active' : ''}`}>
              精选
            </Link>
            <Link to="/search" className={`shopops-mall-nav-link${isNavActive('/search') ? ' is-active' : ''}`}>
              全部商品
            </Link>
            <Link
              to="/flash-sales"
              className={`shopops-mall-nav-link${isNavActive('/flash-sales') ? ' is-active' : ''}`}
            >
              秒杀
            </Link>
            <Link to="/coupons" className={`shopops-mall-nav-link${isNavActive('/coupons') ? ' is-active' : ''}`}>
              领券
            </Link>
            {status === 'authenticated' ? (
              <>
                <Link to="/orders" className={`shopops-mall-nav-link${isNavActive('/orders') ? ' is-active' : ''}`}>
                  订单
                </Link>
                <Link
                  to="/addresses"
                  className={`shopops-mall-nav-link${isNavActive('/addresses') ? ' is-active' : ''}`}
                >
                  地址
                </Link>
              </>
            ) : null}
          </nav>
        </div>

        <Space size={12} wrap>
          <form onSubmit={handleSearch} style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <Input
              aria-label="站内搜索"
              placeholder="搜索商品…"
              value={keyword}
              onChange={(event) => setKeyword(event.target.value)}
              prefix={<SearchOutlined style={{ color: '#9ca3af' }} />}
              style={{ width: 200, borderRadius: 9999, background: '#fafafa' }}
              allowClear
            />
            <Button htmlType="submit" className="shopops-pill-btn" style={{ display: 'none' }}>
              搜索
            </Button>
          </form>

          <Link
            to={cartHref}
            data-testid="cart-link"
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              height: 34,
              paddingInline: 14,
              borderRadius: 9999,
              border: '1px solid #e4e4e7',
              fontSize: 13,
              fontWeight: 500,
              color: '#111111',
              background: '#ffffff',
            }}
          >
            {status === 'authenticated' && effectiveStoreId ? (
              <Badge count={cartCount} size="small" overflowCount={99} color="#0a0a0a" offset={[6, -1]}>
                <span style={{ paddingRight: 4 }}>购物车</span>
              </Badge>
            ) : (
              '购物车'
            )}
          </Link>

          {/* Storefront intentionally exposes no ops console entry to guests/consumers. */}
          {status === 'authenticated' ? (
            <UserMenu />
          ) : (
            <Space size={8}>
              <Button type="text" href="/login" style={{ fontWeight: 500 }}>
                登录
              </Button>
              <Button type="primary" href="/register" className="shopops-pill-btn">
                注册
              </Button>
            </Space>
          )}
        </Space>
      </Header>

      <Content
        style={{
          padding: '28px 28px 48px',
          width: '100%',
          maxWidth: 1280,
          margin: '0 auto',
          background: '#ffffff',
        }}
      >
        <Outlet />
      </Content>

      <Footer
        style={{
          textAlign: 'center',
          background: '#fafafa',
          borderTop: '1px solid #efefef',
          padding: '20px 24px',
        }}
      >
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          ShopOps 商城 · 商品与库存数据实时来自后端接口
        </Typography.Text>
      </Footer>
    </Layout>
  );
}
