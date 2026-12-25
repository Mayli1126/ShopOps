import type { ReactNode } from 'react';
import { Card, Layout, Typography } from 'antd';

export function AuthLayout({ children }: { children: ReactNode }) {
  return (
    <Layout style={{ minHeight: '100vh', background: '#f5f7fb' }}>
      <Layout.Content
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          padding: '32px 16px',
        }}
      >
        <Card style={{ width: '100%', maxWidth: 420 }} variant="borderless">
          <Typography.Title level={2} style={{ marginBottom: 4 }}>
            ShopOps
          </Typography.Title>
          <Typography.Paragraph type="secondary">
            电商运营 Agent 平台 · 前端骨架
          </Typography.Paragraph>
          {children}
        </Card>
      </Layout.Content>
    </Layout>
  );
}
