import type { MenuProps } from 'antd';
import { Menu } from 'antd';
import { useLocation, useNavigate } from 'react-router-dom';
import { buildOpsMenuItems, accessContextFromAuth, type MenuItemModel } from '@/app/menu';
import { OPS_ROUTE_SPECS } from '@/app/routeConfig';
import { useAuthStore } from '@/auth/authStore';

function toAntdItems(items: MenuItemModel[]): MenuProps['items'] {
  return items.map((item) =>
    item.children
      ? {
          key: item.key,
          type: 'group' as const,
          label: item.label,
          children: item.children.map((child) => ({ key: child.key, label: child.label })),
        }
      : { key: item.key, label: item.label },
  );
}

function activeMenuPath(pathname: string): string {
  let active = '/ops';
  for (const spec of OPS_ROUTE_SPECS) {
    if (!spec.nav) continue;
    if (pathname === spec.path || pathname.startsWith(`${spec.path}/`)) {
      if (spec.path.length > active.length) active = spec.path;
    }
  }
  return active;
}

export function SideMenu({ collapsed }: { collapsed?: boolean }) {
  const navigate = useNavigate();
  const location = useLocation();
  const authState = useAuthStore();
  const items = buildOpsMenuItems(accessContextFromAuth(authState));
  const selected = activeMenuPath(location.pathname);

  return (
    <Menu
      mode="inline"
      theme="light"
      inlineCollapsed={collapsed}
      selectedKeys={[selected]}
      items={toAntdItems(items)}
      onClick={({ key }) => {
        if (!key.startsWith('group:') && key !== location.pathname) navigate(key);
      }}
      style={{ borderInlineEnd: 0 }}
    />
  );
}
