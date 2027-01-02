import type { ReactNode } from 'react';
import { Card, Layout, Typography } from 'antd';

export function AuthLayout({ children }: { children: ReactNode }) {
  return (
    <Layout style={{ minHeight: '100vh', background: '#fafafa' }}>
      <Layout.Content
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          padding: '40px 16px',
        }}
      >
        <Card
          style={{
            width: '100%',
            maxWidth: 400,
            borderRadius: 10,
            border: '1px solid #e4e4e7',
            padding: '8px 4px',
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 18 }}>
            <span className="shopops-brand-mark">SO</span>
            <div>
              <div style={{ fontSize: 17, fontWeight: 700, color: '#0a0a0a', letterSpacing: '-0.02em' }}>
                ShopOps
              </div>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                电商与智能运营平台
              </Typography.Text>
            </div>
          </div>
          {children}
        </Card>
      </Layout.Content>
    </Layout>
  );
}
