import { useRef, useState } from 'react';
import { Alert, Button, Card, Input, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { consumerSupportApi } from '@/api/support';
import type { SupportTicket } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatSanitizedJson } from '@/pages/ops/approvalUtils';
import {
  SUPPORT_CONTENT_MAX_LENGTH,
  canReplySupportTicket,
  supportIntentLabel,
  supportMessageStatusLabel,
  supportPriorityColor,
  supportPriorityLabel,
  supportSenderTypeLabel,
  supportTicketStatusColor,
  supportTicketStatusLabel,
  validateSupportContent,
} from '@/pages/ops/supportUtils';
import { useConsumerResource } from './useConsumerResource';

function ConsumerReplyForm({
  ticketId,
  onReplied,
}: {
  ticketId: string;
  onReplied: () => void | Promise<void>;
}) {
  const [content, setContent] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ content: string } | null>(null);

  const action = useIdempotentAction(`support:message:${ticketId}`, (key) => {
    if (!payloadRef.current) throw new Error('missing support message payload');
    return consumerSupportApi.addMessage(ticketId, payloadRef.current, key);
  });

  const submit = async () => {
    if (action.pending) return;
    const validated = validateSupportContent(content);
    if (validated.error || !validated.value) {
      setValidationError(validated.error ?? '请输入消息内容');
      return;
    }
    setValidationError(null);
    payloadRef.current = { content: validated.value };
    const result = await action.run();
    if (result) {
      setContent('');
      await onReplied();
    }
  };

  return (
    <Space direction="vertical" size="small" style={{ width: '100%' }}>
      {validationError ? (
        <Alert
          type="warning"
          showIcon
          message={validationError}
          data-testid="support-reply-validation-error"
        />
      ) : null}
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message="消息发送失败"
          description={errorMessage(action.error)}
          data-testid="support-reply-error"
        />
      ) : null}
      <Input.TextArea
        aria-label="追加消息"
        data-testid="support-reply-input"
        placeholder={`请输入消息内容（最多 ${SUPPORT_CONTENT_MAX_LENGTH} 字）`}
        value={content}
        maxLength={SUPPORT_CONTENT_MAX_LENGTH}
        showCount
        autoSize={{ minRows: 2, maxRows: 5 }}
        disabled={action.pending}
        onChange={(event) => setContent(event.target.value)}
      />
      <Button
        type="primary"
        loading={action.pending}
        disabled={action.pending}
        data-testid="support-reply-submit"
        onClick={() => void submit()}
      >
        发送消息
      </Button>
    </Space>
  );
}

export function SupportDetailPage() {
  const { ticketId } = useParams<{ ticketId: string }>();
  const resource = useConsumerResource<SupportTicket>(
    ticketId ? `support-ticket:${ticketId}` : '',
    (signal) => consumerSupportApi.get(ticketId as string, { signal }),
  );
  usePageTitle('工单详情 - ShopOps 商城', '查看客服工单详情、消息与引用并追加消息。');
  const [notice, setNotice] = useState<string | null>(null);

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载工单详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该工单"
          description="只能查看当前登录用户本人的客服工单。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="工单不存在"
          description="工单不存在或对当前账号不可见。"
          action={
            <Link to="/support">
              <Button type="primary">返回客服支持</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="工单详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={resource.retry}
      />
    );
  }

  const ticket = resource.data;
  if (!ticket) {
    return (
      <StateView
        kind="not-found"
        title="工单不存在"
        description="未找到可展示的工单。"
        action={
          <Link to="/support">
            <Button type="primary">返回客服支持</Button>
          </Link>
        }
      />
    );
  }

  const messages = ticket.messages ?? [];

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="support-detail">
      <Link to="/support">返回客服支持</Link>
      <div>
        <Typography.Title level={2}>工单详情</Typography.Title>
        <Space wrap>
          <Typography.Text strong>工单号：{ticket.id}</Typography.Text>
          <Tag
            color={supportTicketStatusColor(ticket.status)}
            data-testid="support-detail-status"
          >
            {supportTicketStatusLabel(ticket.status)}
          </Tag>
          <Tag>{supportIntentLabel(ticket.intent)}</Tag>
          {ticket.priority ? (
            <Tag color={supportPriorityColor(ticket.priority)}>
              {supportPriorityLabel(ticket.priority)}
            </Tag>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="support-detail-notice" />
      ) : null}

      <Card title="工单信息" size="small">
        <Space direction="vertical" size="small">
          <Typography.Text>关联订单：{ticket.order_id || '未关联'}</Typography.Text>
          {ticket.closed_at ? (
            <Typography.Text>关闭时间：{ticket.closed_at}</Typography.Text>
          ) : null}
          {ticket.version != null ? (
            <Typography.Text>版本：{ticket.version}</Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="消息记录" size="small" data-testid="support-messages">
        {messages.length === 0 ? (
          <Typography.Text type="secondary">暂无消息记录。</Typography.Text>
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {messages.map((message) => (
              <Card key={message.id} size="small" data-testid={`support-message-${message.id}`}>
                <Space direction="vertical" size={4} style={{ width: '100%' }}>
                  <Space wrap>
                    <Tag>{supportSenderTypeLabel(message.sender_type)}</Tag>
                    <Tag>{supportMessageStatusLabel(message.status)}</Tag>
                    {message.sent_at ? (
                      <Typography.Text type="secondary">{message.sent_at}</Typography.Text>
                    ) : null}
                  </Space>
                  <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
                    {message.content}
                  </Typography.Paragraph>
                  {message.citations_json && message.citations_json.length > 0 ? (
                    <div>
                      <Typography.Text strong>引用</Typography.Text>
                      <pre
                        data-testid={`support-message-citations-${message.id}`}
                        style={{
                          margin: '4px 0 0',
                          padding: 8,
                          background: '#fafafa',
                          borderRadius: 6,
                          whiteSpace: 'pre-wrap',
                          wordBreak: 'break-word',
                          maxHeight: 180,
                          overflow: 'auto',
                        }}
                      >
                        {formatSanitizedJson(message.citations_json)}
                      </pre>
                    </div>
                  ) : null}
                </Space>
              </Card>
            ))}
          </Space>
        )}
      </Card>

      <Card title="追加消息" size="small">
        {canReplySupportTicket(ticket.status) ? (
          <ConsumerReplyForm
            ticketId={ticket.id}
            onReplied={() => {
              setNotice('消息已发送，已刷新工单。');
              resource.retry();
            }}
          />
        ) : (
          <Typography.Text type="secondary" data-testid="support-reply-closed">
            工单已关闭，不可追加消息。
          </Typography.Text>
        )}
      </Card>
    </Space>
  );
}
