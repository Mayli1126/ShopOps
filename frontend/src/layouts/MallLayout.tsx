import { useState, type FormEvent } from 'react';
import { Button, Input, Layout, Space, Typography } from 'antd';
import { Link, Outlet, useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { UserMenu } from '@/components/layout/UserMenu';

const { Header, Content, Footer } = Layout;

export function MallLayout() {
  const status = useAuthStore((state) => state.status);
  const navigate = useNavigate();
  const [keyword, setKeyword] = useState('');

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
            <Link to="/cart">购物车</Link>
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
