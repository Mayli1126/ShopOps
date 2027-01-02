import { Avatar, Dropdown, Space, Typography, type MenuProps } from 'antd';
import { DashboardOutlined, LogoutOutlined, ShopOutlined, UserOutlined } from '@ant-design/icons';
import { useLocation, useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';

export function UserMenu() {
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const logout = useAuthStore((state) => state.logout);
  const navigate = useNavigate();
  const location = useLocation();

  if (!user) return null;
  const displayName = user.nickname || user.username;
  const isPlatformAdmin = user.platform_role === 'PLATFORM_ADMIN';
  const hasMerchantRole = !isPlatformAdmin && stores.length > 0;
  const inOps = location.pathname === '/ops' || location.pathname.startsWith('/ops/');

  const roleLabel = isPlatformAdmin
    ? '平台管理员'
    : hasMerchantRole
      ? '商家账号'
      : '消费者账号';

  const items: MenuProps['items'] = [
    {
      key: 'identity',
      label: (
        <div style={{ lineHeight: 1.3 }}>
          <div style={{ fontWeight: 600, color: '#111111', fontSize: 13 }}>{displayName}</div>
          <div style={{ fontSize: 11, color: '#6b7280' }}>{roleLabel}</div>
        </div>
      ),
      disabled: true,
    },
    { type: 'divider' },
  ];

  // Role-scoped workspace switching: completely hidden from guests and consumers.
  const workspaceItems: MenuProps['items'] = [];
  if (isPlatformAdmin && !inOps) {
    workspaceItems.push({ key: 'platform', label: '平台管理端', icon: <DashboardOutlined /> });
  } else if (hasMerchantRole) {
    workspaceItems.push(
      inOps
        ? { key: 'mall', label: '返回商城前台', icon: <ShopOutlined /> }
        : { key: 'ops', label: '商家工作台', icon: <DashboardOutlined /> },
    );
  }
  if (workspaceItems.length > 0) {
    items.push(...workspaceItems, { type: 'divider' });
  }
  items.push({ key: 'logout', label: '退出登录', icon: <LogoutOutlined /> });

  return (
    <Dropdown
      trigger={['click']}
      menu={{
        items,
        onClick: async ({ key }) => {
          if (key === 'ops') {
            navigate('/ops');
          } else if (key === 'platform') {
            navigate('/ops/traces');
          } else if (key === 'mall') {
            navigate('/');
          } else if (key === 'logout') {
            await logout();
            navigate('/login', { replace: true });
          }
        },
      }}
    >
      <Space
        style={{
          cursor: 'pointer',
          height: 34,
          lineHeight: 1,
          padding: '0 12px 0 4px',
          borderRadius: 9999,
          border: '1px solid #e4e4e7',
          background: '#ffffff',
          display: 'inline-flex',
          alignItems: 'center',
        }}
        aria-label="用户菜单"
      >
        <Avatar
          size={26}
          icon={<UserOutlined />}
          style={{ background: '#0a0a0a', color: '#ffffff' }}
        />
        <Typography.Text style={{ fontSize: 13, fontWeight: 500, color: '#111111' }}>
          {displayName}
        </Typography.Text>
      </Space>
    </Dropdown>
  );
}
