import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { canAccess } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { ForbiddenPage } from '@/pages/common/ForbiddenPage';
import { StateView } from '@/components/states/StateView';
import type { RouteAccess } from '@/types';
import { loginPath, SessionErrorState } from './RequireAuth';

export function RequireAccess({ access, children }: { access: RouteAccess; children: ReactNode }) {
  const status = useAuthStore((state) => state.status);
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const location = useLocation();

  if (status === 'unknown') return <StateView kind="loading" description="正在检查登录状态…" />;
  if (status === 'error') return <SessionErrorState />;
  if (status !== 'authenticated') {
    return <Navigate to={loginPath(`${location.pathname}${location.search}`)} replace />;
  }

  const allowed = canAccess(access, {
    authenticated: true,
    platformRole: user?.platform_role ?? null,
    stores,
    selectedStoreId,
  });
  if (!allowed) return <ForbiddenPage />;
  return <>{children}</>;
}
