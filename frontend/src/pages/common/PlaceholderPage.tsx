import { Alert, Space, Tag, Typography } from 'antd';
import type { RouteSpec } from '@/app/routeConfig';

export interface PlaceholderPageProps {
  route: RouteSpec;
  extra?: React.ReactNode;
}

/**
 * Real renderable skeleton page for T04. It intentionally shows no fake lists,
 * metrics, approvals or business data; every page states that it is a placeholder.
 */
export function PlaceholderPage({ route, extra }: PlaceholderPageProps) {
  return (
    <div data-testid="placeholder-page" data-route={route.path}>
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <div>
          <Typography.Title level={2}>{route.title}</Typography.Title>
          <Space wrap>
            <Tag color="blue">{route.group}</Tag>
            <Tag>路由：{route.path}</Tag>
            <Tag color="gold">占位 · 待接后端</Tag>
          </Space>
        </div>
        <Typography.Paragraph type="secondary">{route.description}</Typography.Paragraph>
        <Alert
          type="info"
          showIcon
          message="占位 · 待接后端"
          description="当前页面为 T04 前端骨架，未接入真实业务接口，不展示或伪造业务列表、指标、审批结果或运行数据。后续任务将按契约接入真实接口与状态。"
        />
        {extra}
      </Space>
    </div>
  );
}
