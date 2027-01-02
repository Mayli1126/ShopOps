import { useCallback, useEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import {
  CloseOutlined,
  CustomerServiceOutlined,
  RobotOutlined,
  SendOutlined,
  ShopOutlined,
  UserOutlined,
} from '@ant-design/icons';
import { Alert, Avatar, Button, Input, Space, Tag, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { newIdempotencyKey } from '@/api/ids';
import {
  mallAssistantApi,
  type MallAssistantCitation,
  type MallAssistantConfig,
  type MallAssistantHistoryItem,
} from '@/api/mallAssistant';
import { consumerSupportApi } from '@/api/support';
import { errorMessage } from '@/api/errors';
import type { SupportMessage, SupportTicket } from '@/api/types';
import { formatDateTime } from '@/pages/consumer/consumerUtils';

export interface CustomerServiceDrawerProps {
  open: boolean;
  onClose: () => void;
  storeId: string;
  storeName: string;
  productId?: string;
  productTitle?: string;
  orderId?: string;
}

interface LocalAiMessage {
  key: string;
  role: 'user' | 'assistant';
  content: string;
  citations?: MallAssistantCitation[];
  shouldHandoff?: boolean;
  handoffMessage?: string;
}

const DEFAULT_PRODUCT_QUESTIONS = [
  '这个适合什么场景用？',
  '买哪个规格比较合适？',
  '拍下多久发货？支持退换吗？',
];

const DEFAULT_ORDER_QUESTIONS = [
  '帮我催一下发货进度',
  '订单现在到哪一步了？',
  '申请退换货怎么操作？',
];

const DEFAULT_CONFIG = (storeId: string, isOrderContext: boolean): MallAssistantConfig => ({
  store_id: storeId,
  ai_enabled: true,
  welcome_message: isOrderContext
    ? '您好！关于这笔订单的发货进度、物流状态或售后问题都可以问我，如需催发货可随时转人工跟进。'
    : '您好！关于这件商品的适用场景、怎么选规格、发货与退换规则都可以问我，需要的话随时转人工。',
  quick_questions: isOrderContext ? DEFAULT_ORDER_QUESTIONS : DEFAULT_PRODUCT_QUESTIONS,
  tone: 'FRIENDLY',
  handoff_message: '这个问题我帮您转接人工客服跟进处理，确认后将在当前窗口继续沟通。',
});

const WINDOW_RECT_KEY = 'shopops:cs-window-rect';
const MIN_W = 300;
const MIN_H = 340;
const DEFAULT_W = 336;
const DEFAULT_H = 420;

interface WindowRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

function clampRect(rect: WindowRect): WindowRect {
  const vw = typeof window !== 'undefined' ? window.innerWidth : 1440;
  const vh = typeof window !== 'undefined' ? window.innerHeight : 900;
  const maxW = Math.max(MIN_W, Math.min(760, vw - 24));
  const maxH = Math.max(MIN_H, Math.min(820, vh - 32));
  const width = Math.max(MIN_W, Math.min(maxW, rect.width));
  const height = Math.max(MIN_H, Math.min(maxH, rect.height));
  const x = Math.max(8, Math.min(vw - width - 8, rect.x));
  const y = Math.max(8, Math.min(vh - height - 8, rect.y));
  return { x, y, width, height };
}

function defaultWindowRect(): WindowRect {
  const vw = typeof window !== 'undefined' ? window.innerWidth : 1440;
  const vh = typeof window !== 'undefined' ? window.innerHeight : 900;
  return clampRect({
    x: vw - DEFAULT_W - 20,
    y: vh - DEFAULT_H - 20,
    width: DEFAULT_W,
    height: DEFAULT_H,
  });
}

function loadWindowRect(): WindowRect {
  try {
    const raw = window.sessionStorage.getItem(WINDOW_RECT_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<WindowRect>;
      if (
        typeof parsed.x === 'number' &&
        typeof parsed.y === 'number' &&
        typeof parsed.width === 'number' &&
        typeof parsed.height === 'number'
      ) {
        return clampRect(parsed as WindowRect);
      }
    }
  } catch {
    // Ignore storage errors.
  }
  return defaultWindowRect();
}

export function CustomerServiceDrawer({
  open,
  onClose,
  storeId,
  storeName,
  productId,
  productTitle,
  orderId,
}: CustomerServiceDrawerProps) {
  const isOrderContext = Boolean(orderId && !productId);
  const [config, setConfig] = useState<MallAssistantConfig>(() => DEFAULT_CONFIG(storeId, isOrderContext));
  const [configLoading, setConfigLoading] = useState(false);
  const [messages, setMessages] = useState<LocalAiMessage[]>([]);
  const [inputValue, setInputValue] = useState('');
  const [sending, setSending] = useState(false);
  const [chatError, setChatError] = useState<string | null>(null);

  // Seamless in-drawer handoff state: once ticket created, stay in the exact same drawer!
  const [ticket, setTicket] = useState<SupportTicket | null>(null);
  const [ticketMessages, setTicketMessages] = useState<SupportMessage[]>([]);
  const [handoffPending, setHandoffPending] = useState(false);

  const sessionStorageKey = useMemo(
    () => `shopops:cs:${storeId}:${productId ?? ''}:${orderId ?? ''}`,
    [orderId, productId, storeId],
  );

  useEffect(() => {
    if (!open || !storeId) return;
    const controller = new AbortController();
    setConfigLoading(true);
    setChatError(null);
    mallAssistantApi
      .getConfig(storeId, controller.signal)
      .then((cfg) => {
        if (controller.signal.aborted) return;
        setConfig(cfg);
        setConfigLoading(false);
        setMessages((prev) =>
          prev.length > 0
            ? prev
            : [
                {
                  key: 'welcome',
                  role: 'assistant',
                  content: cfg.ai_enabled ? cfg.welcome_message : cfg.handoff_message,
                  shouldHandoff: !cfg.ai_enabled,
                  handoffMessage: cfg.handoff_message,
                },
              ],
        );
      })
      .catch(() => {
        if (controller.signal.aborted) return;
        const fallback = DEFAULT_CONFIG(storeId, isOrderContext);
        setConfig(fallback);
        setConfigLoading(false);
        setMessages((prev) =>
          prev.length > 0
            ? prev
            : [
                {
                  key: 'welcome',
                  role: 'assistant',
                  content: fallback.welcome_message,
                },
              ],
        );
      });
    return () => controller.abort();
  }, [isOrderContext, open, storeId]);

  // Restore lightweight session history (no extra DB table for AI pre-handoff chat).
  useEffect(() => {
    if (!open) return;
    try {
      const saved = window.sessionStorage.getItem(sessionStorageKey);
      if (saved) {
        const parsed = JSON.parse(saved) as { ticketId?: string; messages?: LocalAiMessage[] };
        if (Array.isArray(parsed.messages) && parsed.messages.length > 0) {
          setMessages(parsed.messages);
        }
        if (parsed.ticketId) {
          void consumerSupportApi
            .get(parsed.ticketId)
            .then((loaded) => {
              setTicket(loaded);
              setTicketMessages(loaded.messages ?? []);
            })
            .catch(() => undefined);
        }
      }
    } catch {
      // Ignore storage failures.
    }
  }, [open, sessionStorageKey]);

  useEffect(() => {
    if (!open) return;
    try {
      window.sessionStorage.setItem(
        sessionStorageKey,
        JSON.stringify({ ticketId: ticket?.id, messages: messages.slice(-20) }),
      );
    } catch {
      // Ignore storage failures.
    }
  }, [messages, open, sessionStorageKey, ticket?.id]);

  // Poll real support ticket messages while in human-agent mode inside the same drawer.
  useEffect(() => {
    if (!open || !ticket?.id || ticket.status === 'CLOSED') return;
    const timer = window.setInterval(() => {
      void consumerSupportApi
        .get(ticket.id)
        .then((latest) => {
          setTicket(latest);
          setTicketMessages(latest.messages ?? []);
        })
        .catch(() => undefined);
    }, 6000);
    return () => window.clearInterval(timer);
  }, [open, ticket?.id, ticket?.status]);

  const buildHandoffSummary = useCallback(() => {
    const lines: string[] = [];
    if (productTitle) lines.push(`咨询商品：${productTitle}`);
    if (orderId) lines.push(`关联订单：${orderId}`);
    const recent = messages
      .filter((m) => m.key !== 'welcome')
      .slice(-6)
      .map((m) => `${m.role === 'user' ? '买家' : 'AI助手'}：${m.content.slice(0, 180)}`);
    if (recent.length > 0) {
      lines.push('--- 转人工前对话摘要 ---', ...recent);
    } else {
      lines.push('买家请求接入人工客服咨询。');
    }
    return lines.join('\n').slice(0, 4800);
  }, [messages, orderId, productTitle]);

  const handleTransferToHuman = useCallback(
    async (customFirstMessage?: string) => {
      if (handoffPending || ticket) return;
      setHandoffPending(true);
      setChatError(null);
      try {
        const content = customFirstMessage?.trim() || buildHandoffSummary();
        const created = await consumerSupportApi.create(
          {
            order_id: orderId,
            intent: 'HUMAN',
            content,
          },
          newIdempotencyKey(),
          { storeId },
        );
        setTicket(created);
        setTicketMessages(created.messages ?? []);
      } catch (caught) {
        setChatError(`转人工失败：${errorMessage(caught)}`);
      } finally {
        setHandoffPending(false);
      }
    },
    [buildHandoffSummary, handoffPending, orderId, storeId, ticket],
  );

  const handleSend = useCallback(
    async (rawText: string) => {
      const text = rawText.trim();
      if (!text || sending || handoffPending) return;
      setInputValue('');
      setChatError(null);

      // Human ticket mode: send straight into the live support ticket stream in the same drawer.
      if (ticket) {
        setSending(true);
        try {
          await consumerSupportApi.addMessage(ticket.id, { content: text }, newIdempotencyKey());
          const latest = await consumerSupportApi.get(ticket.id);
          setTicket(latest);
          setTicketMessages(latest.messages ?? []);
        } catch (caught) {
          setChatError(errorMessage(caught));
        } finally {
          setSending(false);
        }
        return;
      }

      // If store disabled AI reception, create a human ticket seamlessly right away.
      if (!config.ai_enabled) {
        const userEntry: LocalAiMessage = {
          key: `u-${Date.now()}`,
          role: 'user',
          content: text,
        };
        setMessages((prev) => [...prev, userEntry]);
        await handleTransferToHuman(
          [
            productTitle ? `咨询商品：${productTitle}` : '',
            orderId ? `关联订单：${orderId}` : '',
            text,
          ]
            .filter(Boolean)
            .join('\n'),
        );
        return;
      }

      const history: MallAssistantHistoryItem[] = messages
        .filter((m) => m.key !== 'welcome')
        .slice(-6)
        .map((m) => ({ role: m.role, content: m.content }));

      const userKey = `u-${Date.now()}`;
      setMessages((prev) => [...prev, { key: userKey, role: 'user', content: text }]);
      setSending(true);
      try {
        const resp = await mallAssistantApi.chat({
          store_id: storeId,
          message: text,
          product_id: productId,
          order_id: orderId,
          history,
        });
        setMessages((prev) => [
          ...prev,
          {
            key: `a-${Date.now()}`,
            role: 'assistant',
            content: resp.reply,
            citations: resp.citations,
            shouldHandoff: resp.should_handoff,
            handoffMessage: resp.handoff_message,
          },
        ]);
      } catch (caught) {
        setChatError(errorMessage(caught));
        setMessages((prev) => [
          ...prev,
          {
            key: `err-${Date.now()}`,
            role: 'assistant',
            content: '智能客服暂时不可用，您可以稍后重试或直接转接人工客服。',
            shouldHandoff: true,
          },
        ]);
      } finally {
        setSending(false);
      }
    },
    [config.ai_enabled, handleTransferToHuman, handoffPending, messages, orderId, productId, productTitle, sending, storeId, ticket],
  );

  const bubbleItems = useMemo(() => {
    const aiBubbles = messages.map((msg) => ({
      key: msg.key,
      placement: msg.role === 'user' ? ('end' as const) : ('start' as const),
      avatar:
        msg.role === 'user'
          ? { icon: <UserOutlined />, style: { background: '#0a0a0a', color: '#ffffff' } }
          : { icon: <RobotOutlined />, style: { background: '#f4f4f5', color: '#0a0a0a' } },
      content: (
        <div style={{ whiteSpace: 'pre-wrap', fontSize: 13.5, lineHeight: 1.6 }}>
          {msg.content}
          {msg.citations && msg.citations.length > 0 ? (
            <div style={{ marginTop: 8, paddingTop: 8, borderTop: '1px solid #ececef', display: 'flex', flexWrap: 'wrap', gap: 6 }}>
              {msg.citations.map((cite, idx) => (
                <Tag
                  key={`${cite.title}-${idx}`}
                  style={{
                    margin: 0,
                    fontSize: 11,
                    background: '#fafafa',
                    borderColor: '#e4e4e7',
                    color: '#52525b',
                  }}
                >
                  参考：《{cite.title}》{cite.scope_override ? '（本店规则）' : ''}
                </Tag>
              ))}
            </div>
          ) : null}
          {msg.shouldHandoff && !ticket ? (
            <div style={{ marginTop: 10 }}>
              <Button
                size="small"
                type="primary"
                className="shopops-pill-btn"
                icon={<CustomerServiceOutlined />}
                loading={handoffPending}
                data-testid="drawer-handoff-btn"
                onClick={() => void handleTransferToHuman()}
              >
                转人工客服
              </Button>
            </div>
          ) : null}
        </div>
      ),
    }));

    if (!ticket) return aiBubbles;

    // Human ticket message divider
    const divider = {
      key: 'handoff-divider',
      placement: 'start' as const,
      avatar: undefined as { icon: JSX.Element; style: Record<string, string> } | undefined,
      content: (
        <Tag
          icon={<CustomerServiceOutlined />}
          style={{
            margin: 0,
            background: '#0a0a0a',
            color: '#ffffff',
            borderColor: '#0a0a0a',
            borderRadius: 9999,
            paddingInline: 12,
          }}
          data-testid="drawer-human-active"
        >
          已接入人工客服 · 工单持续同步中
        </Tag>
      ),
    };

    const humanBubbles = ticketMessages.map((msg) => {
      const isUser = msg.sender_type === 'USER';
      return {
        key: `t-${msg.id}`,
        placement: isUser ? ('end' as const) : ('start' as const),
        avatar: isUser
          ? { icon: <UserOutlined />, style: { background: '#0a0a0a', color: '#ffffff' } }
          : { icon: <CustomerServiceOutlined />, style: { background: '#18181b', color: '#ffffff' } },
      content: (
        <div style={{ whiteSpace: 'pre-wrap', fontSize: 13.5, lineHeight: 1.6 }}>
          <div style={{ fontSize: 11, color: isUser ? '#d4d4d8' : '#71717a', marginBottom: 4 }}>
            {isUser ? '我' : msg.sender_type === 'STAFF' ? '商家客服' : '客服助手'}
            {msg.sent_at ? ` · ${formatDateTime(msg.sent_at)}` : ''}
          </div>
          {msg.content}
        </div>
      ),
      };
    });

    return [...aiBubbles, divider, ...humanBubbles];
  }, [handleTransferToHuman, handoffPending, messages, ticket, ticketMessages]);

  const scrollEndRef = useRef<HTMLDivElement | null>(null);
  const [rect, setRect] = useState<WindowRect>(() => loadWindowRect());
  const dragRef = useRef<{
    mode: 'move' | 'resize-nw' | 'resize-se';
    startX: number;
    startY: number;
    origin: WindowRect;
  } | null>(null);

  useEffect(() => {
    try {
      window.sessionStorage.setItem(WINDOW_RECT_KEY, JSON.stringify(rect));
    } catch {
      // Ignore storage errors.
    }
  }, [rect]);

  useEffect(() => {
    const onWindowResize = () => setRect((prev) => clampRect(prev));
    window.addEventListener('resize', onWindowResize);
    return () => window.removeEventListener('resize', onWindowResize);
  }, []);

  useEffect(() => {
    const onPointerMove = (event: PointerEvent) => {
      const active = dragRef.current;
      if (!active) return;
      const dx = event.clientX - active.startX;
      const dy = event.clientY - active.startY;
      if (active.mode === 'move') {
        setRect(
          clampRect({
            ...active.origin,
            x: active.origin.x + dx,
            y: active.origin.y + dy,
          }),
        );
      } else if (active.mode === 'resize-nw') {
        const vw = window.innerWidth;
        const vh = window.innerHeight;
        const nextWidth = Math.max(MIN_W, Math.min(760, vw - 24, active.origin.width - dx));
        const nextHeight = Math.max(MIN_H, Math.min(820, vh - 32, active.origin.height - dy));
        const appliedDw = nextWidth - active.origin.width;
        const appliedDh = nextHeight - active.origin.height;
        setRect(
          clampRect({
            x: active.origin.x - appliedDw,
            y: active.origin.y - appliedDh,
            width: nextWidth,
            height: nextHeight,
          }),
        );
      } else {
        setRect(
          clampRect({
            ...active.origin,
            width: active.origin.width + dx,
            height: active.origin.height + dy,
          }),
        );
      }
    };
    const onPointerUp = () => {
      dragRef.current = null;
    };
    window.addEventListener('pointermove', onPointerMove);
    window.addEventListener('pointerup', onPointerUp);
    window.addEventListener('pointercancel', onPointerUp);
    return () => {
      window.removeEventListener('pointermove', onPointerMove);
      window.removeEventListener('pointerup', onPointerUp);
      window.removeEventListener('pointercancel', onPointerUp);
    };
  }, []);

  const beginDrag = (mode: 'move' | 'resize-nw' | 'resize-se') => (event: ReactPointerEvent) => {
    const target = event.target as HTMLElement | null;
    if (mode === 'move' && target?.closest('button, a, input, textarea')) return;
    event.preventDefault();
    dragRef.current = {
      mode,
      startX: event.clientX,
      startY: event.clientY,
      origin: rect,
    };
  };

  useEffect(() => {
    scrollEndRef.current?.scrollIntoView?.({ behavior: 'smooth', block: 'end' });
  }, [messages.length, ticketMessages.length, ticket?.id]);

  if (!open) return null;

  return (
    <section
      role="dialog"
      aria-label={`${storeName} 在线客服`}
      data-testid="customer-service-drawer"
      style={{
        position: 'fixed',
        left: rect.x,
        top: rect.y,
        zIndex: 1000,
        width: rect.width,
        height: rect.height,
        display: 'flex',
        flexDirection: 'column',
        background: '#ffffff',
        border: '1px solid #e4e4e7',
        borderRadius: 14,
        boxShadow: '0 16px 40px rgba(0, 0, 0, 0.12)',
        overflow: 'hidden',
      }}
    >
      {/* Top-left resize handle (convenient when docked in bottom-right corner) */}
      <div
        role="separator"
        aria-label="调整客服窗口大小（左上角）"
        title="拖拽调整窗口大小"
        onPointerDown={beginDrag('resize-nw')}
        style={{
          position: 'absolute',
          top: 0,
          left: 0,
          width: 14,
          height: 14,
          cursor: 'nwse-resize',
          zIndex: 2,
        }}
      />

      {/* Compact draggable header */}
      <div
        onPointerDown={beginDrag('move')}
        title="按住拖动客服窗口"
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 8,
          padding: '10px 14px',
          borderBottom: '1px solid #efefef',
          background: '#fafafa',
          flexShrink: 0,
          cursor: 'move',
          userSelect: 'none',
        }}
      >
        <Space size={6} style={{ minWidth: 0 }}>
          <ShopOutlined style={{ fontSize: 13, color: '#0a0a0a' }} />
          <span
            style={{
              fontSize: 13,
              fontWeight: 600,
              color: '#0a0a0a',
              whiteSpace: 'nowrap',
              overflow: 'hidden',
              textOverflow: 'ellipsis',
              maxWidth: 165,
            }}
          >
            {storeName}
          </span>
          <Tag
            style={{
              margin: 0,
              fontSize: 10.5,
              lineHeight: '18px',
              paddingInline: 7,
              borderRadius: 9999,
              background: ticket ? '#0a0a0a' : '#ffffff',
              color: ticket ? '#ffffff' : '#52525b',
              borderColor: ticket ? '#0a0a0a' : '#e4e4e7',
            }}
          >
            {ticket ? '人工客服中' : config.ai_enabled ? 'AI 助手接待' : '人工直连'}
          </Tag>
        </Space>
        <Button
          type="text"
          size="small"
          icon={<CloseOutlined style={{ fontSize: 12 }} />}
          aria-label="关闭客服窗口"
          onClick={onClose}
          style={{ width: 26, height: 26, padding: 0, color: '#71717a' }}
        />
      </div>

      {/* Body */}
      <div style={{ flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column', padding: 12, gap: 10 }}>
        {/* Context ribbon */}
        {productTitle || orderId ? (
          <div
            style={{
              padding: '6px 10px',
              background: '#fafafa',
              border: '1px solid #ececef',
              borderRadius: 8,
              fontSize: 11.5,
              color: '#52525b',
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center',
              gap: 8,
              flexShrink: 0,
            }}
          >
            <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {productTitle ? `当前商品：${productTitle}` : `关联订单：${orderId}`}
            </span>
            {ticket ? (
              <Link to={`/support/${ticket.id}`} style={{ fontSize: 11, color: '#0a0a0a', flexShrink: 0 }}>
                历史记录 →
              </Link>
            ) : (
              <Button
                type="link"
                size="small"
                loading={handoffPending}
                style={{ padding: 0, height: 'auto', fontSize: 11.5, color: '#0a0a0a', flexShrink: 0 }}
                onClick={() => void handleTransferToHuman()}
              >
                转人工
              </Button>
            )}
          </div>
        ) : null}

        {chatError ? (
          <Alert
            type="error"
            showIcon
            message={chatError}
            closable
            onClose={() => setChatError(null)}
            style={{ padding: '6px 10px', fontSize: 12 }}
          />
        ) : null}

        {/* Minimalist Swiss chat stream */}
        <div
          style={{
            flex: 1,
            minHeight: 0,
            overflowY: 'auto',
            paddingRight: 2,
            display: 'flex',
            flexDirection: 'column',
            gap: 10,
          }}
        >
          {bubbleItems.map((item) => {
            const isEnd = item.placement === 'end';
            if (item.key === 'handoff-divider') {
              return (
                <div key={item.key} style={{ textAlign: 'center', paddingBlock: 2 }}>
                  {item.content}
                </div>
              );
            }
            return (
              <div
                key={item.key}
                style={{
                  display: 'flex',
                  flexDirection: isEnd ? 'row-reverse' : 'row',
                  alignItems: 'flex-start',
                  gap: 8,
                }}
              >
                <Avatar
                  size={24}
                  icon={item.avatar?.icon}
                  style={{ flexShrink: 0, fontSize: 12, ...(item.avatar?.style ?? {}) }}
                />
                <div
                  style={{
                    maxWidth: '82%',
                    padding: '8px 11px',
                    borderRadius: 10,
                    fontSize: 12.5,
                    border: isEnd ? '1px solid #0a0a0a' : '1px solid #ececef',
                    background: isEnd ? '#0a0a0a' : '#fafafa',
                    color: isEnd ? '#ffffff' : '#111111',
                  }}
                >
                  {item.content}
                </div>
              </div>
            );
          })}
          <div ref={scrollEndRef} />
        </div>

        {/* Quick question prompt chips before handoff */}
        {!ticket && config.ai_enabled && config.quick_questions.length > 0 && messages.length <= 2 && !configLoading ? (
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6, flexShrink: 0 }}>
            {config.quick_questions.map((q, i) => (
              <Button
                key={`q-${i}`}
                size="small"
                className="shopops-pill-btn"
                style={{
                  fontSize: 11.5,
                  height: 26,
                  paddingInline: 10,
                  color: '#27272a',
                  borderColor: '#e4e4e7',
                  background: '#ffffff',
                }}
                onClick={() => void handleSend(q)}
              >
                {q}
              </Button>
            ))}
          </div>
        ) : null}

        {/* Minimalist composer */}
        <div
          style={{
            display: 'flex',
            alignItems: 'flex-end',
            gap: 6,
            border: '1px solid #e4e4e7',
            borderRadius: 10,
            padding: '6px 8px',
            background: '#ffffff',
            flexShrink: 0,
          }}
        >
          <Input.TextArea
            autoSize={{ minRows: 1, maxRows: 3 }}
            variant="borderless"
            value={inputValue}
            disabled={sending || handoffPending || ticket?.status === 'CLOSED'}
            placeholder={
              ticket?.status === 'CLOSED'
                ? '当前工单已关闭'
                : ticket
                  ? '输入消息发送给人工客服…'
                  : isOrderContext
                    ? '问发货进度、物流或催发货…'
                    : '问适用场景、选规格或发货退换…'
            }
            onChange={(event) => setInputValue(event.target.value)}
            onPressEnter={(event) => {
              if (!event.shiftKey) {
                event.preventDefault();
                void handleSend(inputValue);
              }
            }}
            style={{ padding: 0, resize: 'none', fontSize: 12.5 }}
          />
          <Button
            type="primary"
            shape="circle"
            size="small"
            icon={<SendOutlined style={{ fontSize: 11 }} />}
            loading={sending || handoffPending}
            disabled={!inputValue.trim() || ticket?.status === 'CLOSED'}
            aria-label="发送消息"
            onClick={() => void handleSend(inputValue)}
            style={{ flexShrink: 0, width: 26, height: 26 }}
          />
        </div>

        <Typography.Text type="secondary" style={{ fontSize: 10.5, textAlign: 'center', lineHeight: 1.3 }}>
          {ticket
            ? '已连接本店真实工单，商家回复自动同步。'
            : 'AI 回复仅供参考，退款/赔偿/催发以人工确认为准。'}
        </Typography.Text>
      </div>

      {/* Bottom-right resize grip */}
      <div
        role="separator"
        aria-label="调整客服窗口大小（右下角）"
        title="拖拽调整窗口大小"
        onPointerDown={beginDrag('resize-se')}
        style={{
          position: 'absolute',
          right: 2,
          bottom: 2,
          width: 14,
          height: 14,
          cursor: 'nwse-resize',
          zIndex: 2,
          background:
            'linear-gradient(135deg, transparent 50%, #d4d4d8 50%, #d4d4d8 62%, transparent 62%, transparent 76%, #a1a1aa 76%, #a1a1aa 88%, transparent 88%)',
          borderBottomRightRadius: 10,
        }}
      />
    </section>
  );
}
