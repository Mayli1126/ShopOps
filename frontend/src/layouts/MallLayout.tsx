import { Button, Layout, Space, Typography, Tag } from 'antd';
import { Link, Outlet } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { UserMenu } from '@/components/layout/UserMenu';

const { Header, Content, Footer } = Layout;

export function MallLayout() {
  const status = useAuthStore((state) => state.status);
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
            <Link to="/flash-sales">秒杀</Link>
            <Link to="/coupons">优惠券</Link>
            <Link to="/cart">购物车</Link>
          </Space>
          <Tag color="gold">占位 · 待接后端</Tag>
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
          ShopOps 前端骨架（T04）· 页面为占位状态，不展示伪造业务数据
        </Typography.Text>
      </Footer>
    </Layout>
  );
}
