import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';

export function safeNextPath(value: string | null | undefined): string {
  if (!value || !value.startsWith('/') || value.startsWith('//')) return '/';
  return value;
}

export function loginPath(next: string): string {
  return `/login?next=${encodeURIComponent(next)}`;
}

export function SessionErrorState({ description }: { description?: string }) {
  return (
    <StateView
      kind="error"
      title="会话检查失败"
      description={description ?? '暂时无法确认登录状态，请检查网络后重试。'}
      onRetry={() => {
        void useAuthStore.getState().bootstrap();
      }}
    />
  );
}

export function RequireAuth({ children }: { children: ReactNode }) {
  const status = useAuthStore((state) => state.status);
  const location = useLocation();
  if (status === 'unknown') return <StateView kind="loading" description="正在检查登录状态…" />;
  if (status === 'error') return <SessionErrorState />;
  if (status !== 'authenticated') {
    const next = `${location.pathname}${location.search}`;
    return <Navigate to={loginPath(next)} replace />;
  }
  return <>{children}</>;
}
