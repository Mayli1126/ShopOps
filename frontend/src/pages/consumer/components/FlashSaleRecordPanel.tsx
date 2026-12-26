import { useCallback, useEffect, useRef, useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { errorMessage } from '@/api/errors';
import { mallMarketingApi } from '@/api/marketing';
import type { FlashSaleRecord } from '@/api/types';
import { formatDateTime } from '../consumerUtils';
import {
  flashSaleRecordStatusColor,
  flashSaleRecordStatusLabel,
} from '@/pages/ops/marketingUtils';

export interface FlashSaleRecordPanelProps {
  initialRecord: FlashSaleRecord;
}

const MAX_AUTO_POLLS = 10;
const POLL_INTERVAL_MS = 1500;

export function FlashSaleRecordPanel({ initialRecord }: FlashSaleRecordPanelProps) {
  const [record, setRecord] = useState<FlashSaleRecord>(initialRecord);
  const [refreshing, setRefreshing] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [pollCount, setPollCount] = useState(0);
  const inFlightRef = useRef(false);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const refresh = useCallback(async () => {
    if (inFlightRef.current) return;
    inFlightRef.current = true;
    setRefreshing(true);
    try {
      const next = await mallMarketingApi.getFlashSaleRecord(initialRecord.id);
      if (mountedRef.current) {
        setRecord(next);
        setError(null);
      }
    } catch (caught) {
      if (mountedRef.current) setError(caught);
    } finally {
      inFlightRef.current = false;
      if (mountedRef.current) setRefreshing(false);
    }
  }, [initialRecord.id]);

  useEffect(() => {
    if (record.status !== 'PENDING_ORDER') return undefined;
    if (pollCount >= MAX_AUTO_POLLS) return undefined;
    const timer = window.setTimeout(() => {
      setPollCount((count) => count + 1);
      void refresh();
    }, POLL_INTERVAL_MS);
    return () => window.clearTimeout(timer);
  }, [record.status, pollCount, refresh]);

  const orderLink =
    (record.status === 'ORDER_CREATED' || record.status === 'PAID') && record.order_id ? (
      <Link to={`/orders/${record.order_id}`} data-testid="flash-record-order-link">
        查看订单：{record.order_id}
      </Link>
    ) : null;

  return (
    <Card title="抢购记录结果" size="small" data-testid="flash-record-panel">
      <Space direction="vertical" size="small" style={{ width: '100%' }}>
        <Space wrap>
          <Tag
            color={flashSaleRecordStatusColor(record.status)}
            data-testid="flash-record-status"
          >
            {flashSaleRecordStatusLabel(record.status)}
          </Tag>
          <Typography.Text strong>记录号：{record.id}</Typography.Text>
          <Typography.Text>数量：{record.quantity}</Typography.Text>
          {record.idempotency_key ? (
            <Typography.Text type="secondary">
              幂等键：{record.idempotency_key}
            </Typography.Text>
          ) : null}
        </Space>
        <Space wrap size="middle">
          <Typography.Text type="secondary">活动：{record.activity_id}</Typography.Text>
          <Typography.Text type="secondary">
            活动商品：{record.activity_item_id}
          </Typography.Text>
          {orderLink}
        </Space>
        {record.status === 'ORDER_CREATED' || record.status === 'PAID' ? (
          record.order_id ? null : (
            <Typography.Text type="secondary" data-testid="flash-record-no-order">
              订单号尚未返回，请刷新结果。
            </Typography.Text>
          )
        ) : null}
        {record.status === 'FAILED' ? (
          <Alert
            type="error"
            showIcon
            message="抢购失败，未生成有效订单；库存与限购名额以后端归还结果为准。"
            data-testid="flash-record-failed"
          />
        ) : null}
        {record.status === 'PENDING_ORDER' ? (
          <Typography.Text type="secondary" data-testid="flash-record-pending">
            正在排队创建订单，页面会自动轮询结果；也可手动刷新。
          </Typography.Text>
        ) : null}
        {error ? (
          <Alert
            type="error"
            showIcon
            message="刷新抢购结果失败"
            description={errorMessage(error)}
            data-testid="flash-record-error"
          />
        ) : null}
        <Space wrap>
          <Button
            size="small"
            loading={refreshing}
            disabled={refreshing}
            data-testid="refresh-flash-record"
            onClick={() => void refresh()}
          >
            刷新结果
          </Button>
          {record.status === 'PENDING_ORDER' && pollCount >= MAX_AUTO_POLLS ? (
            <Typography.Text type="secondary">
              自动轮询已达上限，请手动刷新或稍后查看订单。
            </Typography.Text>
          ) : null}
          <Typography.Text type="secondary">
            最后刷新：{formatDateTime(new Date().toISOString())}
          </Typography.Text>
        </Space>
        <Typography.Text type="secondary">
          抢购结果与订单号以后端返回为准；状态为 ORDER_CREATED/PAID 且存在订单号时可跳转订单详情。
        </Typography.Text>
      </Space>
    </Card>
  );
}
