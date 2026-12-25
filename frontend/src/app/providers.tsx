import { useEffect, type ReactNode } from 'react';
import { App as AntdApp, ConfigProvider } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import { onSessionExpired } from '@/api/client';
import { useAuthStore } from '@/auth/authStore';
import { themeConfig } from '@/styles/theme';
import { AppErrorBoundary } from './AppErrorBoundary';

function SessionBootstrap() {
  useEffect(() => {
    void useAuthStore.getState().bootstrap();
    return onSessionExpired(() => {
      useAuthStore.getState().clearSession();
    });
  }, []);
  return null;
}

export function AppProviders({ children }: { children: ReactNode }) {
  return (
    <ConfigProvider locale={zhCN} theme={themeConfig}>
      <AntdApp>
        <AppErrorBoundary>
          <SessionBootstrap />
          {children}
        </AppErrorBoundary>
      </AntdApp>
    </ConfigProvider>
  );
}
