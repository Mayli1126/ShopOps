import type { ReactNode } from 'react';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { SessionErrorState } from './RequireAuth';

export function RequireStore({ children }: { children: ReactNode }) {
  const status = useAuthStore((state) => state.status);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);

  if (status === 'unknown') return <StateView kind="loading" description="正在检查登录状态…" />;
  if (status === 'error') return <SessionErrorState />;
  if (status !== 'authenticated') {
    return <StateView kind="forbidden" title="需要登录" description="请先登录后访问店铺页面。" />;
  }
  if (stores.length === 0) {
    return (
      <StateView
        kind="forbidden"
        title="暂无店铺访问权限"
        description="当前账号尚未加入任何店铺，无法访问店铺运营页面。"
      />
    );
  }
  if (!selectedStoreId) {
    return (
      <StateView
        kind="empty"
        title="请选择店铺"
        description="请先在顶部选择要操作的店铺。"
      />
    );
  }
  return <>{children}</>;
}
