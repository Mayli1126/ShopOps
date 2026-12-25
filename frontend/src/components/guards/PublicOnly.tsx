import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { safeNextPath, SessionErrorState } from './RequireAuth';

export function PublicOnly({ children }: { children: ReactNode }) {
  const status = useAuthStore((state) => state.status);
  const location = useLocation();
  if (status === 'unknown') return <StateView kind="loading" description="正在检查登录状态…" />;
  if (status === 'error') return <SessionErrorState />;
  if (status === 'authenticated') {
    const next = safeNextPath(new URLSearchParams(location.search).get('next'));
    return <Navigate to={next} replace />;
  }
  return <>{children}</>;
}
