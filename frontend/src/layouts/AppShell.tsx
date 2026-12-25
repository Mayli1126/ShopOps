import { MenuFoldOutlined, MenuUnfoldOutlined } from '@ant-design/icons';
import { Button, Layout, Space, Typography } from 'antd';
import { useState } from 'react';
import { Outlet } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { SideMenu } from '@/components/layout/SideMenu';
import { StoreSwitcher } from '@/components/layout/StoreSwitcher';
import { UserMenu } from '@/components/layout/UserMenu';

const { Header, Sider, Content } = Layout;

export function AppShell() {
  const [collapsed, setCollapsed] = useState(false);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeEpoch = useAuthStore((state) => state.storeEpoch);

  return (
    <Layout style={{ minHeight: '100vh' }}>
      <Sider
        collapsible
        collapsed={collapsed}
        onCollapse={setCollapsed}
        trigger={null}
        breakpoint="lg"
        collapsedWidth={64}
        width={240}
        theme="light"
        style={{ borderInlineEnd: '1px solid #f0f0f0' }}
      >
        <div
          style={{
            height: 64,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'center',
            fontWeight: 700,
            fontSize: collapsed ? 16 : 20,
            color: '#1677ff',
            cursor: 'pointer',
          }}
        >
          {collapsed ? 'SO' : 'ShopOps 运营端'}
        </div>
        <SideMenu collapsed={collapsed} />
      </Sider>
      <Layout>
        <Header
          style={{
            background: '#fff',
            borderBottom: '1px solid #f0f0f0',
            paddingInline: 20,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 16,
            flexWrap: 'wrap',
            height: 'auto',
            minHeight: 64,
          }}
        >
          <Space>
            <Button
              type="text"
              aria-label={collapsed ? '展开菜单' : '收起菜单'}
              icon={collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
              onClick={() => setCollapsed((value) => !value)}
            />
            <Typography.Text strong>运营工作台</Typography.Text>
          </Space>
          <Space wrap>
            <StoreSwitcher />
            <UserMenu />
          </Space>
        </Header>
        <Content style={{ padding: 24, background: '#f5f7fb' }}>
          <div key={`${selectedStoreId ?? 'no-store'}:${storeEpoch}`}>
            <Outlet />
          </div>
        </Content>
      </Layout>
    </Layout>
  );
}
