import { useEffect, useRef, useState } from 'react';
import {
  ArrowLeftOutlined,
  CustomerServiceOutlined,
  ReloadOutlined,
  RobotOutlined,
  SendOutlined,
  SyncOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { Alert, Avatar, Button, Card, Collapse, Descriptions, Input, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import { opsSupportApi } from '@/api/support';
import type { SupportMessage, SupportTicket } from '@/api/types';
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

const QUICK_REPLIES = [
  '您好，正在为您核实，请稍等一下~',
  '已为您登记加急处理，有进展会第一时间通知您。',
  '方便提供一下您的订单号或收货信息吗？',
  '该问题已处理完毕，如还有疑问随时联系我们。',
];

const HANDOFF_MARKER = '--- 转人工前对话摘要 ---';

function formatShortTime(value?: string | null): string {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return date.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  });
}

function splitMessageContent(content: string): { main: string; transcript: string | null } {
  const index = content.indexOf(HANDOFF_MARKER);
  if (index === -1) return { main: content, transcript: null };
  return {
    main: content.slice(0, index).trim(),
    transcript: content.slice(index + HANDOFF_MARKER.length).trim(),
  };
}

function isOutboundSender(senderType?: string | null): boolean {
  const upper = (senderType ?? '').toUpperCase();
  return upper !== 'USER' && upper !== 'CUSTOMER' && upper !== 'BUYER';
}

function isAgentSender(senderType?: string | null): boolean {
  const upper = (senderType ?? '').toUpperCase();
  return upper === 'AGENT' || upper === 'AI' || upper === 'SYSTEM';
}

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
    <div style={{ padding: '12px 16px 14px', background: '#ffffff' }}>
      {validationError ? (
        <Alert
          type="warning"
          showIcon
          message={validationError}
          data-testid="ops-support-reply-validation-error"
          style={{ marginBottom: 8 }}
        />
      ) : null}
      {action.error ? (
        <Alert
          type="error"
          showIcon
          message="消息发送失败"
          description={errorMessage(action.error)}
          data-testid="ops-support-reply-error"
          style={{ marginBottom: 8 }}
        />
      ) : null}
      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap', marginBottom: 10 }}>
        {QUICK_REPLIES.map((preset) => (
          <Button
            key={preset}
            size="small"
            disabled={action.pending}
            onClick={() => setContent((prev) => (prev ? `${prev} ${preset}` : preset))}
            style={{ fontSize: 12, borderRadius: 999 }}
          >
            {preset}
          </Button>
        ))}
      </div>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
        <Input.TextArea
          aria-label="人工回复消息"
          data-testid="ops-support-reply-input"
          placeholder={`输入回复内容，按 Enter 发送、Shift+Enter 换行（最多 ${SUPPORT_CONTENT_MAX_LENGTH} 字）`}
          value={content}
          maxLength={SUPPORT_CONTENT_MAX_LENGTH}
          autoSize={{ minRows: 2, maxRows: 5 }}
          disabled={action.pending}
          onChange={(event) => setContent(event.target.value)}
          onKeyDown={(event) => {
            if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
              event.preventDefault();
              void submit();
            }
          }}
        />
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <Typography.Text type="secondary" style={{ fontSize: 11 }}>
            {content.length} / {SUPPORT_CONTENT_MAX_LENGTH} · Enter 发送
          </Typography.Text>
          <Button
            type="primary"
            icon={<SendOutlined />}
            loading={action.pending}
            disabled={action.pending}
            data-testid="ops-support-reply-submit"
            onClick={() => void submit()}
          >
            发送回复
          </Button>
        </div>
      </div>
    </div>
  );
}

function ChatBubbleItem({ message }: { message: SupportMessage }) {
  const outbound = isOutboundSender(message.sender_type);
  const agent = isAgentSender(message.sender_type);
  const { main, transcript } = splitMessageContent(message.content ?? '');
  const bubbleClass = outbound ? (agent ? 'is-agent' : 'is-staff') : 'is-buyer';

  return (
    <div
      className={`shopops-cs-msg-row ${outbound ? 'is-outbound' : ''}`}
      data-testid={`ops-support-message-${message.id}`}
    >
      <Avatar
        size={32}
        icon={outbound ? (agent ? <RobotOutlined /> : <CustomerServiceOutlined />) : <UserOutlined />}
        style={{
          flexShrink: 0,
          background: outbound ? (agent ? '#e4e4e7' : '#0a0a0a') : '#f4f4f5',
          color: outbound ? (agent ? '#18181b' : '#ffffff') : '#18181b',
        }}
      />
      <div
        style={{
          display: 'flex',
          flexDirection: 'column',
          alignItems: outbound ? 'flex-end' : 'flex-start',
          minWidth: 0,
          flex: 1,
        }}
      >
        <Space size={6} style={{ marginBottom: 4, fontSize: 11 }} wrap>
          <Typography.Text type="secondary" style={{ fontSize: 11 }}>
            {supportSenderTypeLabel(message.sender_type)}
          </Typography.Text>
          <Tag style={{ margin: 0, fontSize: 10, lineHeight: '16px', paddingInline: 5 }}>
            {supportMessageStatusLabel(message.status)}
          </Tag>
          {message.sent_at ? (
            <Typography.Text type="secondary" style={{ fontSize: 11 }}>
              {formatShortTime(message.sent_at)}
            </Typography.Text>
          ) : null}
          {message.run_id ? (
            <Link
              to={`/ops/agent/runs/${message.run_id}`}
              data-testid={`ops-support-message-run-${message.id}`}
              style={{ fontSize: 11 }}
            >
              Run：{message.run_id}
            </Link>
          ) : null}
        </Space>
        <div className={`shopops-cs-bubble ${bubbleClass}`}>
          {main ? <div>{main}</div> : null}
          {transcript ? (
            <div className="shopops-cs-transcript">
              <div style={{ fontWeight: 600, fontSize: 11, color: '#52525b', marginBottom: 4 }}>
                转人工前 AI 对话记录
              </div>
              <div style={{ whiteSpace: 'pre-wrap' }}>{transcript}</div>
            </div>
          ) : null}
        </div>
        {message.citations_json && message.citations_json.length > 0 ? (
          <div style={{ width: '100%', maxWidth: '76%', marginTop: 6 }}>
            <Collapse
              size="small"
              defaultActiveKey={['citations']}
              items={[
                {
                  key: 'citations',
                  label: `引用证据 (${message.citations_json.length})`,
                  children: (
                    <pre
                      data-testid={`ops-support-message-citations-${message.id}`}
                      style={{
                        margin: 0,
                        padding: 8,
                        background: '#fafafa',
                        borderRadius: 6,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 200,
                        overflow: 'auto',
                        fontSize: 11,
                      }}
                    >
                      {formatSanitizedJson(message.citations_json)}
                    </pre>
                  ),
                },
              ]}
            />
          </div>
        ) : null}
      </div>
    </div>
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
  const [liveTicket, setLiveTicket] = useState<SupportTicket | null>(null);
  const threadEndRef = useRef<HTMLDivElement | null>(null);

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
  usePageTitle('客服会话 - ShopOps 运营端', '与买家实时沟通、查看引用与运行关联并处理工单。');

  const ticket = liveTicket && liveTicket.id === ticketId ? liveTicket : resource.data;

  useEffect(() => {
    if (resource.data) setLiveTicket(resource.data);
  }, [resource.data]);

  // Silent 4s polling so buyer and merchant see new replies in real time.
  const isClosed = ticket?.status === 'CLOSED';
  useEffect(() => {
    if (!ticketId || platformAdmin || isClosed) return undefined;
    const timer = setInterval(() => {
      void opsSupportApi
        .get(ticketId)
        .then((next) => setLiveTicket(next))
        .catch(() => {
          // keep current messages visible during transient polling hiccups
        });
    }, 4000);
    return () => clearInterval(timer);
  }, [isClosed, platformAdmin, ticketId]);

  const messageCount = ticket?.messages?.length ?? 0;
  useEffect(() => {
    threadEndRef.current?.scrollIntoView?.({ behavior: 'smooth', block: 'end' });
  }, [messageCount]);

  const silentRefresh = async () => {
    if (!ticketId) return;
    try {
      const next = await opsSupportApi.get(ticketId);
      setLiveTicket(next);
    } catch {
      resource.retry();
    }
  };

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入客服工单"
        description="客服工单属于店铺业务页面，平台管理员不能进入店铺客服操作。"
      />
    );
  }

  if (resource.loading && !ticket) {
    return <StateView kind="loading" description="正在加载客服会话…" />;
  }

  if (resource.error && !ticket) {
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
      size={14}
      style={{ width: '100%' }}
      data-testid="ops-support-detail"
    >
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
        <Space size={10} wrap>
          <Link to="/ops/support">
            <Button size="small" icon={<ArrowLeftOutlined />}>
              返回工单列表
            </Button>
          </Link>
          <Tag
            color={supportTicketStatusColor(ticket.status)}
            data-testid="ops-support-detail-status"
            style={{ margin: 0 }}
          >
            {supportTicketStatusLabel(ticket.status)}
          </Tag>
          <Tag style={{ margin: 0 }}>{supportIntentLabel(ticket.intent)}</Tag>
          {ticket.priority ? (
            <Tag color={supportPriorityColor(ticket.priority)} style={{ margin: 0 }}>
              {supportPriorityLabel(ticket.priority)}
            </Tag>
          ) : null}
          {!anyWrite ? <Tag style={{ margin: 0 }}>只读</Tag> : null}
        </Space>
        <Space size={8}>
          {!isClosed ? (
            <Tag icon={<SyncOutlined spin />} style={{ margin: 0, fontSize: 11 }}>
              实时同步中
            </Tag>
          ) : null}
          <Button size="small" icon={<ReloadOutlined />} onClick={() => void silentRefresh()}>
            刷新
          </Button>
        </Space>
      </div>

      {notice ? (
        <Alert
          type="success"
          showIcon
          closable
          onClose={() => setNotice(null)}
          message={notice}
          data-testid="ops-support-notice"
        />
      ) : null}

      <div className="shopops-cs-workbench">
        <Card
          size="small"
          styles={{ body: { padding: 0 } }}
          title={
            <Space size={8}>
              <CustomerServiceOutlined />
              <span>实时客服会话</span>
              <Typography.Text type="secondary" style={{ fontSize: 12, fontWeight: 400 }}>
                （共 {messages.length} 条消息）
              </Typography.Text>
            </Space>
          }
          data-testid="ops-support-messages"
        >
          <div className="shopops-cs-thread">
            {messages.length === 0 ? (
              <div style={{ textAlign: 'center', paddingBlock: 48, color: '#71717a' }}>
                暂无消息记录
              </div>
            ) : (
              messages.map((msg) => <ChatBubbleItem key={msg.id} message={msg} />)
            )}
            <div ref={threadEndRef} />
          </div>

          {showMessageComposer ? (
            <OpsReplyForm
              ticketId={ticket.id}
              onReplied={async () => {
                setNotice('消息已发送，已同步最新对话。');
                await silentRefresh();
              }}
            />
          ) : ticket.status === 'CLOSED' ? (
            <div style={{ padding: 16 }}>
              <Typography.Text type="secondary" data-testid="ops-support-reply-closed">
                工单已关闭，不可继续回复。
              </Typography.Text>
            </div>
          ) : (
            <div style={{ padding: 16 }}>
              <Typography.Text type="secondary" data-testid="ops-support-reply-forbidden">
                当前角色只读，不可发送人工消息。
              </Typography.Text>
            </div>
          )}
        </Card>

        <Space direction="vertical" size={14} style={{ width: '100%' }}>
          <Card title="工单信息" size="small">
            <Descriptions column={1} size="small" styles={{ label: { color: '#71717a', width: 76 } }}>
              <Descriptions.Item label="工单号">
                <Typography.Text copyable style={{ fontSize: 12 }}>{ticket.id}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label="关联订单">
                {ticket.order_id ? (
                  <Link to={`/ops/orders/${ticket.order_id}`}>{ticket.order_id}</Link>
                ) : (
                  '未关联'
                )}
              </Descriptions.Item>
              <Descriptions.Item label="处理人">{ticket.assignee_id || '未分配'}</Descriptions.Item>
              {ticket.channel ? <Descriptions.Item label="渠道">{ticket.channel}</Descriptions.Item> : null}
              {ticket.version != null ? (
                <Descriptions.Item label="版本">v{ticket.version}</Descriptions.Item>
              ) : null}
              <Descriptions.Item label="Agent Run">
                {ticket.last_agent_run_id ? (
                  <Link
                    to={`/ops/agent/runs/${ticket.last_agent_run_id}`}
                    data-testid="ops-support-run-link"
                    style={{ fontSize: 12, wordBreak: 'break-all' }}
                  >
                    {ticket.last_agent_run_id}
                  </Link>
                ) : (
                  <Typography.Text type="secondary">暂无关联 Agent Run</Typography.Text>
                )}
              </Descriptions.Item>
              {ticket.closed_at ? (
                <Descriptions.Item label="关闭时间">{formatShortTime(ticket.closed_at)}</Descriptions.Item>
              ) : null}
            </Descriptions>
          </Card>

          {(showAssign || showTransfer || showResolve || showClose) ? (
            <Card title="工单操作" size="small">
              <Space direction="vertical" size={8} style={{ width: '100%' }}>
                {showAssign ? (
                  <Button block data-testid="ops-support-assign" onClick={() => setActionKind('assign')}>
                    分配 / 转交
                  </Button>
                ) : null}
                {showTransfer ? (
                  <Button block data-testid="ops-support-transfer" onClick={() => setActionKind('transfer')}>
                    转人工 / 接管
                  </Button>
                ) : null}
                {showResolve ? (
                  <Button block type="primary" data-testid="ops-support-resolve" onClick={() => setActionKind('resolve')}>
                    解决工单
                  </Button>
                ) : null}
                {showClose ? (
                  <Button block danger data-testid="ops-support-close" onClick={() => setActionKind('close')}>
                    关闭工单
                  </Button>
                ) : null}
              </Space>
            </Card>
          ) : null}
        </Space>
      </div>

      {actionKind ? (
        <SupportActionModal
          kind={actionKind}
          ticket={ticket}
          onClose={() => setActionKind(null)}
          onSuccess={async () => {
            const label = ACTION_SUCCESS_LABELS[actionKind];
            setActionKind(null);
            setNotice(`${label}成功，已刷新工单。`);
            await silentRefresh();
          }}
        />
      ) : null}
    </Space>
  );
}
