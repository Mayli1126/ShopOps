import { MenuFoldOutlined, MenuUnfoldOutlined } from '@ant-design/icons';
import { Button, Layout, Space, Typography } from 'antd';
import { useState } from 'react';
import { Outlet, useLocation } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { OPS_ROUTE_SPECS } from '@/app/routeConfig';
import { SideMenu } from '@/components/layout/SideMenu';
import { StoreSwitcher } from '@/components/layout/StoreSwitcher';
import { UserMenu } from '@/components/layout/UserMenu';

const { Header, Sider, Content } = Layout;

function currentPageTitle(pathname: string): string {
  let matched = '运营工作台';
  let bestLen = -1;
  for (const spec of OPS_ROUTE_SPECS) {
    if (pathname === spec.path && spec.path.length > bestLen) {
      return spec.title;
    }
    const base = spec.path.split('/:')[0];
    if (base && pathname.startsWith(`${base}/`) && base.length > bestLen) {
      matched = spec.title;
      bestLen = base.length;
    }
  }
  return matched;
}

export function AppShell() {
  const [collapsed, setCollapsed] = useState(false);
  const location = useLocation();
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeEpoch = useAuthStore((state) => state.storeEpoch);
  const pageTitle = currentPageTitle(location.pathname);

  return (
    <Layout className="shopops-ops-shell" style={{ height: '100vh', overflow: 'hidden', background: '#fafafa' }}>
      <Sider
        className="shopops-ops-sider"
        collapsible
        collapsed={collapsed}
        onCollapse={setCollapsed}
        trigger={null}
        breakpoint="lg"
        collapsedWidth={64}
        width={232}
        theme="light"
        style={{
          borderInlineEnd: '1px solid #e4e4e7',
          background: '#ffffff',
          height: '100vh',
          overflow: 'hidden',
          flexShrink: 0,
        }}
      >
        <div
          style={{
            height: 60,
            flexShrink: 0,
            display: 'flex',
            alignItems: 'center',
            justifyContent: collapsed ? 'center' : 'flex-start',
            paddingInline: collapsed ? 0 : 18,
            gap: 10,
            borderBottom: '1px solid #efefef',
          }}
        >
          <span className="shopops-brand-mark">SO</span>
          {!collapsed ? (
            <div style={{ display: 'flex', flexDirection: 'column', lineHeight: 1.15 }}>
              <span style={{ fontWeight: 650, fontSize: 14, color: '#0a0a0a', letterSpacing: '-0.01em' }}>
                ShopOps
              </span>
              <span style={{ fontSize: 11, color: '#6b7280' }}>运营工作台</span>
            </div>
          ) : null}
        </div>
        <div
          className="shopops-sider-menu"
          style={{ flex: 1, minHeight: 0, overflowY: 'auto', overflowX: 'hidden', paddingBlock: 6 }}
        >
          <SideMenu collapsed={collapsed} />
        </div>
      </Sider>
      <Layout
        style={{
          background: '#fafafa',
          minWidth: 0,
          height: '100vh',
          overflow: 'hidden',
          display: 'flex',
          flexDirection: 'column',
        }}
      >
        <Header
          style={{
            flexShrink: 0,
            zIndex: 20,
            background: '#ffffff',
            borderBottom: '1px solid #e4e4e7',
            paddingInline: 24,
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 16,
            flexWrap: 'nowrap',
            height: 60,
            lineHeight: '60px',
          }}
        >
          <Space size={12} style={{ minWidth: 0, flexShrink: 0 }}>
            <Button
              type="text"
              size="small"
              aria-label={collapsed ? '展开菜单' : '收起菜单'}
              icon={collapsed ? <MenuUnfoldOutlined /> : <MenuFoldOutlined />}
              onClick={() => setCollapsed((value) => !value)}
              style={{ color: '#52525b' }}
            />
            <span style={{ width: 1, height: 16, background: '#e4e4e7', display: 'inline-block' }} />
            <Typography.Text strong style={{ fontSize: 14, color: '#0a0a0a', whiteSpace: 'nowrap' }}>
              {pageTitle}
            </Typography.Text>
          </Space>
          <Space size={12} style={{ flexShrink: 0 }}>
            <StoreSwitcher />
            <UserMenu />
          </Space>
        </Header>
        <Content
          className="shopops-ops-content"
          style={{ flex: 1, minHeight: 0, overflowY: 'auto', padding: 24, background: '#fafafa' }}
        >
          <div key={`${selectedStoreId ?? 'no-store'}:${storeEpoch}`} style={{ maxWidth: 1440, margin: '0 auto' }}>
            <Outlet />
          </div>
        </Content>
      </Layout>
    </Layout>
  );
}
