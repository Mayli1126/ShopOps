import { useRef, useState } from 'react';
import { Alert, Button, Card, Input, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsSupportApi } from '@/api/support';
import type { SupportTicket } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import { SupportActionModal, type SupportActionKind } from './components/SupportActionModal';
import {
  SUPPORT_CONTENT_MAX_LENGTH,
  canAssignSupportTicket,
  canCloseSupportTicket,
  canReplySupportTicket,
  canResolveSupportTicket,
  canSendSupportMessage,
  canTransferSupportTicket,
  supportIntentLabel,
  supportMessageStatusLabel,
  supportPriorityColor,
  supportPriorityLabel,
  supportSenderTypeLabel,
  supportTicketStatusColor,
  supportTicketStatusLabel,
  validateSupportContent,
} from './supportUtils';

function OpsReplyForm({
  ticketId,
  onReplied,
}: {
  ticketId: string;
  onReplied: () => void | Promise<void>;
}) {
  const [content, setContent] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);
  const payloadRef = useRef<{ content: string } | null>(null);

  const action = useIdempotentAction(`ops:support:message:${ticketId}`, (key) => {
    if (!payloadRef.current) throw new Error('missing support message payload');
    return opsSupportApi.sendMessage(ticketId, payloadRef.current, key);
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
          data-testid="ops-support-reply-validation-error"
        />
      ) : null}
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message="消息发送失败"
          description={errorMessage(action.error)}
          data-testid="ops-support-reply-error"
        />
      ) : null}
      <Input.TextArea
        aria-label="人工回复消息"
        data-testid="ops-support-reply-input"
        placeholder={`请输入回复内容（最多 ${SUPPORT_CONTENT_MAX_LENGTH} 字）`}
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
        data-testid="ops-support-reply-submit"
        onClick={() => void submit()}
      >
        发送回复
      </Button>
    </Space>
  );
}

const ACTION_SUCCESS_LABELS: Record<SupportActionKind, string> = {
  assign: '工单分配',
  transfer: '转人工',
  resolve: '解决工单',
  close: '关闭工单',
};

export function OpsSupportDetailPage() {
  const { ticketId } = useParams<{ ticketId: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const [actionKind, setActionKind] = useState<SupportActionKind | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const canMessage = canSendSupportMessage(storeRole, user?.platform_role);
  const canAssign = canAssignSupportTicket(storeRole, user?.platform_role);
  const canTransfer = canTransferSupportTicket(storeRole, user?.platform_role);
  const canResolve = canResolveSupportTicket(storeRole, user?.platform_role);
  const canClose = canCloseSupportTicket(storeRole, user?.platform_role);
  const anyWrite = canMessage || canAssign || canTransfer || canResolve || canClose;

  const resource = useConsumerResource<SupportTicket>(
    ticketId && !platformAdmin
      ? `ops-support-ticket:${ticketId}:${selectedStoreId ?? ''}`
      : '',
    (signal) => opsSupportApi.get(ticketId as string, { signal }),
  );
  usePageTitle('工单详情 - ShopOps 运营端', '查看客服工单、消息、引用与运行关联并按权限处理。');

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入客服工单"
        description="客服工单属于店铺业务页面，平台管理员不能进入店铺客服操作。"
      />
    );
  }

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
          description="当前账号没有查看该店铺客服工单的权限。"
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
            <Link to="/ops/support">
              <Button type="primary">返回客服工单</Button>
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
          <Link to="/ops/support">
            <Button type="primary">返回客服工单</Button>
          </Link>
        }
      />
    );
  }

  const messages = ticket.messages ?? [];
  const showMessageComposer = canMessage && canReplySupportTicket(ticket.status);
  const showAssign = canAssign && ticket.status !== 'CLOSED';
  const showTransfer = canTransfer && ticket.status !== 'CLOSED';
  const showResolve = canResolve && ticket.status !== 'CLOSED' && ticket.status !== 'RESOLVED';
  const showClose = canClose && ticket.status !== 'CLOSED';

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-support-detail"
    >
      <Link to="/ops/support">返回客服工单</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>工单详情</Typography.Title>
          <Space wrap>
            <Typography.Text strong>工单号：{ticket.id}</Typography.Text>
            <Tag
              color={supportTicketStatusColor(ticket.status)}
              data-testid="ops-support-detail-status"
            >
              {supportTicketStatusLabel(ticket.status)}
            </Tag>
            <Tag>{supportIntentLabel(ticket.intent)}</Tag>
            {ticket.priority ? (
              <Tag color={supportPriorityColor(ticket.priority)}>
                {supportPriorityLabel(ticket.priority)}
              </Tag>
            ) : null}
            {!anyWrite ? <Tag>只读</Tag> : null}
          </Space>
        </div>
        <Space wrap>
          {showAssign ? (
            <Button data-testid="ops-support-assign" onClick={() => setActionKind('assign')}>
              分配/转交
            </Button>
          ) : null}
          {showTransfer ? (
            <Button data-testid="ops-support-transfer" onClick={() => setActionKind('transfer')}>
              转人工/接管
            </Button>
          ) : null}
          {showResolve ? (
            <Button data-testid="ops-support-resolve" onClick={() => setActionKind('resolve')}>
              解决工单
            </Button>
          ) : null}
          {showClose ? (
            <Button danger data-testid="ops-support-close" onClick={() => setActionKind('close')}>
              关闭工单
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert type="success" showIcon message={notice} data-testid="ops-support-notice" />
      ) : null}

      <Card title="工单信息" size="small">
        <Space direction="vertical" size="small">
          <Space wrap size="middle">
            <Typography.Text>关联订单：{ticket.order_id || '未关联'}</Typography.Text>
            <Typography.Text>处理人：{ticket.assignee_id || '未分配'}</Typography.Text>
            {ticket.channel ? (
              <Typography.Text type="secondary">渠道：{ticket.channel}</Typography.Text>
            ) : null}
            {ticket.version != null ? (
              <Typography.Text type="secondary">版本：{ticket.version}</Typography.Text>
            ) : null}
          </Space>
          <Space wrap size="middle">
            {ticket.last_agent_run_id ? (
              <Typography.Text>
                Agent Run：
                <Link
                  to={`/ops/agent/runs/${ticket.last_agent_run_id}`}
                  data-testid="ops-support-run-link"
                >
                  {ticket.last_agent_run_id}
                </Link>
              </Typography.Text>
            ) : (
              <Typography.Text type="secondary">暂无关联 Agent Run</Typography.Text>
            )}
            {ticket.closed_at ? (
              <Typography.Text type="secondary">关闭时间：{ticket.closed_at}</Typography.Text>
            ) : null}
          </Space>
        </Space>
      </Card>

      <Card title="消息与引用" size="small" data-testid="ops-support-messages">
        {messages.length === 0 ? (
          <Typography.Text type="secondary">暂无消息记录。</Typography.Text>
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {messages.map((message) => (
              <Card
                key={message.id}
                size="small"
                data-testid={`ops-support-message-${message.id}`}
              >
                <Space direction="vertical" size={4} style={{ width: '100%' }}>
                  <Space wrap>
                    <Tag>{supportSenderTypeLabel(message.sender_type)}</Tag>
                    <Tag>{supportMessageStatusLabel(message.status)}</Tag>
                    {message.sent_at ? (
                      <Typography.Text type="secondary">{message.sent_at}</Typography.Text>
                    ) : null}
                    {message.run_id ? (
                      <Link
                        to={`/ops/agent/runs/${message.run_id}`}
                        data-testid={`ops-support-message-run-${message.id}`}
                      >
                        Run：{message.run_id}
                      </Link>
                    ) : null}
                  </Space>
                  <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
                    {message.content}
                  </Typography.Paragraph>
                  {message.citations_json && message.citations_json.length > 0 ? (
                    <div>
                      <Typography.Text strong>引用</Typography.Text>
                      <pre
                        data-testid={`ops-support-message-citations-${message.id}`}
                        style={{
                          margin: '4px 0 0',
                          padding: 8,
                          background: '#fafafa',
                          borderRadius: 6,
                          whiteSpace: 'pre-wrap',
                          wordBreak: 'break-word',
                          maxHeight: 200,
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

      <Card title="人工回复" size="small">
        {showMessageComposer ? (
          <OpsReplyForm
            ticketId={ticket.id}
            onReplied={() => {
              setNotice('消息已发送，已刷新工单。');
              resource.retry();
            }}
          />
        ) : ticket.status === 'CLOSED' ? (
          <Typography.Text type="secondary" data-testid="ops-support-reply-closed">
            工单已关闭，不可继续回复。
          </Typography.Text>
        ) : (
          <Typography.Text type="secondary" data-testid="ops-support-reply-forbidden">
            当前角色只读，不可发送人工消息。
          </Typography.Text>
        )}
      </Card>

      {actionKind ? (
        <SupportActionModal
          kind={actionKind}
          ticket={ticket}
          onClose={() => setActionKind(null)}
          onSuccess={() => {
            const label = ACTION_SUCCESS_LABELS[actionKind];
            setActionKind(null);
            setNotice(`${label}成功，已刷新工单。`);
            resource.retry();
          }}
        />
      ) : null}
    </Space>
  );
}
