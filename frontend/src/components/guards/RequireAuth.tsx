import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { StateView } from '@/components/states/StateView';
import { useAuthStore } from '@/auth/authStore';

export function safeNextPath(value: string | null | undefined): string {
  if (!value || !value.startsWith('/') || value.startsWith('//')) return '/';
  return value;
}

export function loginPath(next: string): string {
  return `/login?next=${encodeURIComponent(next)}`;
}

export function RequireAuth({ children }: { children: ReactNode }) {
  const status = useAuthStore((state) => state.status);
  const location = useLocation();
  if (status === 'unknown') return <StateView kind="loading" description="正在检查登录状态…" />;
  if (status !== 'authenticated') {
    const next = `${location.pathname}${location.search}`;
    return <Navigate to={loginPath(next)} replace />;
  }
  return <>{children}</>;
}
