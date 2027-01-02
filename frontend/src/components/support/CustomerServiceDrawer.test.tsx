import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { CustomerServiceDrawer } from './CustomerServiceDrawer';

vi.mock('@/api/mallAssistant', () => ({
  mallAssistantApi: {
    getConfig: vi.fn(),
    chat: vi.fn(),
    getStoreSettings: vi.fn(),
    updateStoreSettings: vi.fn(),
  },
}));

vi.mock('@/api/support', () => ({
  consumerSupportApi: {
    create: vi.fn(),
    get: vi.fn(),
    addMessage: vi.fn(),
    list: vi.fn(),
  },
}));

import { mallAssistantApi } from '@/api/mallAssistant';
import { consumerSupportApi } from '@/api/support';

const assistantMock = vi.mocked(mallAssistantApi);
const supportMock = vi.mocked(consumerSupportApi);

describe('CustomerServiceDrawer', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    assistantMock.getConfig.mockResolvedValue({
      store_id: 'store-1',
      ai_enabled: true,
      welcome_message: '欢迎光临测试店铺',
      quick_questions: ['发货时间？'],
      tone: 'FRIENDLY',
      handoff_message: '马上为您转人工客服。',
    });
    assistantMock.chat.mockResolvedValue({
      reply: '本店下单后 24 小时内顺丰发出。',
      citations: [
        { title: '发货时效说明', snippet: '24小时内顺丰发货', scope_override: true },
      ],
      should_handoff: true,
      handoff_reason: 'REFUND_OR_COMPENSATION',
      handoff_message: '马上为您转人工客服。',
      model_used: false,
    });
    supportMock.create.mockResolvedValue({
      id: 'ticket-1',
      store_id: 'store-1',
      user_id: 'user-1',
      status: 'OPEN',
      messages: [
        { id: 'm-1', ticket_id: 'ticket-1', status: 'SENT', sender_type: 'USER', content: '摘要内容', sent_at: '2026-12-30T10:00:00Z' },
      ],
    });
    supportMock.get.mockResolvedValue({
      id: 'ticket-1',
      store_id: 'store-1',
      user_id: 'user-1',
      status: 'WAITING_USER',
      messages: [
        { id: 'm-1', ticket_id: 'ticket-1', status: 'SENT', sender_type: 'USER', content: '摘要内容', sent_at: '2026-12-30T10:00:00Z' },
        { id: 'm-2', ticket_id: 'ticket-1', status: 'SENT', sender_type: 'STAFF', content: '您好，人工客服已接手！', sent_at: '2026-12-30T10:01:00Z' },
      ],
    });
    supportMock.addMessage.mockResolvedValue({
      id: 'm-3',
      ticket_id: 'ticket-1',
      status: 'SENT',
      sender_type: 'USER',
      content: '好的谢谢',
    });
  });

  afterEach(() => cleanup());

  it('answers with store citations and seamlessly switches to live human ticket chat inside the same drawer', async () => {
    render(
      <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <CustomerServiceDrawer
          open
          onClose={() => undefined}
          storeId="store-1"
          storeName="测试店铺"
          productId="product-1"
          productTitle="极简台灯"
        />
      </MemoryRouter>,
    );

    expect(await screen.findByText('欢迎光临测试店铺')).toBeInTheDocument();
    expect(screen.getByText('AI 助手接待')).toBeInTheDocument();

    // Ask quick question
    fireEvent.click(await screen.findByText('发货时间？'));
    expect(await screen.findByText(/24 小时内顺丰发出/)).toBeInTheDocument();
    expect(screen.getByText(/发货时效说明/)).toBeInTheDocument();

    // Seamless in-drawer handoff to human ticket
    fireEvent.click(await screen.findByTestId('drawer-handoff-btn'));
    await waitFor(() =>
      expect(supportMock.create).toHaveBeenCalledWith(
        expect.objectContaining({ intent: 'HUMAN' }),
        expect.any(String),
        { storeId: 'store-1' },
      ),
    );
    expect(await screen.findByTestId('drawer-human-active')).toBeInTheDocument();
    expect(screen.getByText('人工客服中')).toBeInTheDocument();

    // Continue chatting in the exact same drawer via ticket messages API
    const input = screen.getByPlaceholderText('输入消息发送给人工客服…');
    fireEvent.change(input, { target: { value: '好的谢谢' } });
    fireEvent.keyDown(input, { key: 'Enter', code: 'Enter' });
    await waitFor(() =>
      expect(supportMock.addMessage).toHaveBeenCalledWith(
        'ticket-1',
        { content: '好的谢谢' },
        expect.any(String),
      ),
    );
    expect(await screen.findByText('您好，人工客服已接手！')).toBeInTheDocument();
  });
});
