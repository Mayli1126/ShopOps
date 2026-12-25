import { Avatar, Dropdown, Space, Typography } from 'antd';
import { LogoutOutlined, UserOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';

export function UserMenu() {
  const user = useAuthStore((state) => state.user);
  const logout = useAuthStore((state) => state.logout);
  const navigate = useNavigate();

  if (!user) return null;
  const displayName = user.nickname || user.username;

  return (
    <Dropdown
      trigger={['click']}
      menu={{
        items: [
          {
            key: 'identity',
            label: user.platform_role === 'PLATFORM_ADMIN' ? '平台管理员' : '当前账号',
            disabled: true,
          },
          { type: 'divider' },
          { key: 'logout', label: '退出登录', icon: <LogoutOutlined /> },
        ],
        onClick: async ({ key }) => {
          if (key === 'logout') {
            await logout();
            navigate('/login', { replace: true });
          }
        },
      }}
    >
      <Space style={{ cursor: 'pointer' }} aria-label="用户菜单">
        <Avatar size="small" icon={<UserOutlined />} />
        <Typography.Text>{displayName}</Typography.Text>
      </Space>
    </Dropdown>
  );
}
