import { useEffect, useState, type FormEvent } from 'react';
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
  const effectiveStoreId = urlStoreId || cartStoreId;
  const cartHref = urlStoreId ? `/cart?store_id=${encodeURIComponent(urlStoreId)}` : '/cart';

  useEffect(() => {
    if (status !== 'authenticated') {
      clearCart();
      return;
    }
    if (effectiveStoreId) {
      void refreshCart(effectiveStoreId).catch(() => undefined);
    }
  }, [clearCart, effectiveStoreId, refreshCart, status]);

  const handleSearch = (event: FormEvent) => {
    event.preventDefault();
    const trimmed = keyword.trim();
    navigate(trimmed ? `/search?keyword=${encodeURIComponent(trimmed)}` : '/search');
  };

  return (
    <Layout style={{ minHeight: '100vh' }}>
      <Header
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 16,
          background: '#fff',
          borderBottom: '1px solid #f0f0f0',
          paddingInline: 24,
          flexWrap: 'wrap',
          height: 'auto',
          minHeight: 64,
        }}
      >
        <Space size="large" wrap>
          <Link to="/" style={{ fontSize: 20, fontWeight: 700, color: '#1677ff' }}>
            ShopOps 商城
          </Link>
          <Space wrap>
            <Link to="/">首页</Link>
            <Link to="/search">搜索</Link>
            <Link to="/flash-sales">秒杀</Link>
            <Link to="/coupons">优惠券</Link>
            <Link to={cartHref} data-testid="cart-link">
              {status === 'authenticated' && effectiveStoreId ? (
                <Badge count={cartCount} size="small" overflowCount={99}>
                  <span>购物车</span>
                </Badge>
              ) : (
                '购物车'
              )}
            </Link>
            {status === 'authenticated' ? (
              <>
                <Link to="/orders">我的订单</Link>
                <Link to="/addresses">地址</Link>
              </>
            ) : null}
          </Space>
          <form onSubmit={handleSearch} style={{ display: 'flex', gap: 8 }}>
            <Input
              aria-label="站内搜索"
              placeholder="搜索商品"
              value={keyword}
              onChange={(event) => setKeyword(event.target.value)}
              style={{ width: 180 }}
              allowClear
            />
            <Button htmlType="submit">搜索</Button>
          </form>
        </Space>
        <Space>
          {status === 'authenticated' ? (
            <UserMenu />
          ) : (
            <>
              <Button type="link" href="/login">
                登录
              </Button>
              <Button type="primary" href="/register">
                注册
              </Button>
            </>
          )}
        </Space>
      </Header>
      <Content style={{ padding: 24, width: '100%', maxWidth: 1280, margin: '0 auto' }}>
        <Outlet />
      </Content>
      <Footer style={{ textAlign: 'center' }}>
        <Typography.Text type="secondary">
          ShopOps 商城 · 商品目录数据来自后端接口，不展示伪造商品信息
        </Typography.Text>
      </Footer>
    </Layout>
  );
}
