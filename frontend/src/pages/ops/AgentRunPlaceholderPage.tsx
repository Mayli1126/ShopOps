import { Alert, Space, Tag, Typography } from 'antd';
import { useParams } from 'react-router-dom';
import { findRouteSpec } from '@/app/routeConfig';
import { PlaceholderPage } from '@/pages/common/PlaceholderPage';

export function AgentRunPlaceholderPage() {
  const { runId } = useParams<{ runId: string }>();
  const spec = findRouteSpec('/ops/agent/runs/:runId');
  if (!spec) return null;
  return (
    <PlaceholderPage
      route={spec}
      extra={
        <Space direction="vertical">
          <Tag>Run ID：{runId ?? '-'}</Tag>
          <Alert
            type="info"
            showIcon
            message="SSE 客户端已就绪（占位 · 待接后端）"
            description="已提供 fetch 流式解析、Last-Event-ID 重连、心跳检测与轮询兜底骨架；T21/T24 接入 Run 详情与事件流前不发起真实 SSE 连接，也不展示伪造运行数据。"
          />
          <Typography.Text type="secondary">
            页面刷新后以后端 GET Run 状态为准；SSE 事件仅驱动刷新。
          </Typography.Text>
        </Space>
      }
    />
  );
}
