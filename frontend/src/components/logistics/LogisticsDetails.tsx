import type { ReactNode } from 'react';
import { Space, Tag, Typography } from 'antd';
import type { Logistics } from '@/api/types';
import {
  formatLogisticsTime,
  logisticsEventLabel,
  logisticsStatusColor,
  logisticsStatusLabel,
  sortLogisticsEvents,
} from '@/pages/consumer/logisticsUtils';

export interface LogisticsDetailsProps {
  logistics: Logistics;
  extra?: ReactNode;
}

export function LogisticsDetails({ logistics, extra }: LogisticsDetailsProps) {
  const events = sortLogisticsEvents(logistics.events ?? []);
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="logistics-details">
      <Space wrap data-testid="logistics-summary">
        <Typography.Text>物流单号：{logistics.tracking_no}</Typography.Text>
        <Typography.Text>承运商：{logistics.carrier || '—'}</Typography.Text>
        <Tag color={logisticsStatusColor(logistics.status)} data-testid="logistics-status">
          {logisticsStatusLabel(logistics.status)}
        </Tag>
        <Typography.Text>发货时间：{formatLogisticsTime(logistics.shipped_at)}</Typography.Text>
        <Typography.Text>签收时间：{formatLogisticsTime(logistics.delivered_at)}</Typography.Text>
      </Space>
      {extra}
      {events.length === 0 ? (
        <Typography.Text type="secondary">暂无轨迹事件</Typography.Text>
      ) : (
        <div data-testid="logistics-timeline">
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            {events.map((event) => (
              <div key={event.id} data-testid={`logistics-event-${event.id}`}>
                <Space wrap>
                  <Tag color="blue">{logisticsEventLabel(event.event_code)}</Tag>
                  <Typography.Text type="secondary">
                    {formatLogisticsTime(event.event_time)}
                  </Typography.Text>
                </Space>
                {event.description ? (
                  <Typography.Paragraph style={{ margin: '4px 0 0' }}>
                    {event.description}
                  </Typography.Paragraph>
                ) : null}
              </div>
            ))}
          </Space>
        </div>
      )}
    </Space>
  );
}
