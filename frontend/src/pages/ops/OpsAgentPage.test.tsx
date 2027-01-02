import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { OpsAgentPage } from './OpsAgentPage';

vi.mock('@/api/agent', () => ({
  agentApi: {
    listRuns: vi.fn(),
    createRun: vi.fn(),
    getRun: vi.fn(),
    getTrace: vi.fn(),
    getCheckpoints: vi.fn(),
    cancelRun: vi.fn(),
    resumeRun: vi.fn(),
    eventsPath: (id: string) => `/api/agent/runs/${id}/events`,
  },
}));

vi.mock('@/sse/useRunEvents', () => ({
  useRunEvents: () => ({
    state: {
      status: 'SUCCEEDED',
      progress: 100,
      currentNode: 'done',
      lastSeq: 0,
      lastEventId: null,
      toolCallCount: 0,
      lastToolName: null,
      waitingApprovalId: null,
      errorCode: null,
      terminalReason: null,
      lastHeartbeatAt: null,
    },
    mode: 'sse',
    connectionState: 'open',
    error: null,
    refresh: vi.fn().mockResolvedValue(undefined),
  }),
}));

import { agentApi } from '@/api/agent';

const agentMock = vi.mocked(agentApi);

function renderPage() {
  return render(
    <MemoryRouter
      initialEntries={['/ops/agent']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/ops/agent" element={<OpsAgentPage />} />
        <Route path="/ops/agent/runs/:runId" element={<div>run-detail-route</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('OpsAgentPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    resetAuthStoreForTests();
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'u-1', username: 'admin', platform_role: 'USER' },
      stores: [{ storeId: 'store-1', name: '演示店铺 01', role: 'STORE_ADMIN' }],
      selectedStoreId: 'store-1',
    });
  });

  afterEach(() => {
    cleanup();
  });

  it('groups conversations, sends follow-up with same conversation_id, and renders multi-turn thread', async () => {
    agentMock.listRuns.mockImplementation(async (query) => {
      if (query?.conversation_id) {
        return { items: [], total: 0, page: 1, page_size: 50 };
      }
      return {
        items: [
          {
            run_id: 'run-100',
            trace_id: 'trace-100',
            conversation_id: 'conv-100',
            goal: '排查低库存 SKU',
            status: 'MANUAL',
            execution_mode: 'MULTI',
            progress: 60,
            current_node: 'review',
            created_at: '2026-12-30T10:00:00Z',
          },
          {
            run_id: 'run-101',
            trace_id: 'trace-101',
            conversation_id: 'conv-100',
            goal: '第二个补货 50 件',
            status: 'SUCCEEDED',
            execution_mode: 'SINGLE',
            progress: 100,
            current_node: 'completed',
            created_at: '2026-12-30T10:01:00Z',
          },
        ],
        total: 2,
        page: 1,
        page_size: 30,
      };
    });
    agentMock.createRun
      .mockResolvedValueOnce({
        run_id: 'run-new-1',
        status: 'PENDING',
        trace_id: 'trace-new-1',
      })
      .mockResolvedValueOnce({
        run_id: 'run-new-2',
        status: 'PENDING',
        trace_id: 'trace-new-2',
      });
    agentMock.getRun.mockImplementation(async (runId: string) => {
      if (runId === 'run-new-1') {
        return {
          run_id: 'run-new-1',
          trace_id: 'trace-new-1',
          store_id: 'store-1',
          user_id: 'u-1',
          goal: '看看低库存',
          status: 'SUCCEEDED',
          execution_mode: 'SINGLE',
          progress: 100,
          result_summary: {
            content: '## 结论\n\n建议补货 **SKU-001** 共 50 件。',
          },
          token_input: 320,
          token_output: 120,
          cost_microcents: 4000,
        } as never;
      }
      return {
        run_id: 'run-new-2',
        trace_id: 'trace-new-2',
        store_id: 'store-1',
        user_id: 'u-1',
        goal: '按库存升序排一下',
        status: 'SUCCEEDED',
        execution_mode: 'SINGLE',
        progress: 100,
        result_summary: {
          content: '已按库存升序重新排列。',
        },
        token_input: 200,
        token_output: 80,
        cost_microcents: 2000,
      } as never;
    });
    agentMock.getTrace.mockResolvedValue({
      run_id: 'run-new-1',
      trace_id: 'trace-new-1',
      model_calls: [],
      tool_calls: [],
      approvals: [],
      verifications: [],
      failures: [],
    });
    agentMock.getCheckpoints.mockResolvedValue({ items: [] });

    renderPage();

    fireEvent.click(screen.getByRole('button', { name: /历史/ }));
    expect(await screen.findByText('排查低库存 SKU')).toBeTruthy();
    expect(screen.getByText('2轮')).toBeTruthy();

    fireEvent.click(screen.getByText('库存补货诊断'));
    fireEvent.click(screen.getByRole('button', { name: /发\s*送/ }));

    await waitFor(() => {
      expect(agentMock.createRun).toHaveBeenCalledTimes(1);
    });
    const firstConvId = agentMock.createRun.mock.calls[0][0].conversation_id;
    expect(firstConvId).toBeTruthy();
    expect(await screen.findByText('SKU-001')).toBeTruthy();

    // Send a follow-up in the same conversation
    const input = screen.getByPlaceholderText(/继续追问/);
    fireEvent.change(input, { target: { value: '按库存升序排一下' } });
    fireEvent.click(screen.getByRole('button', { name: /发\s*送/ }));

    await waitFor(() => {
      expect(agentMock.createRun).toHaveBeenCalledTimes(2);
    });
    expect(agentMock.createRun.mock.calls[1][0].conversation_id).toBe(firstConvId);
    expect(await screen.findByText('已按库存升序重新排列。')).toBeTruthy();
  });

  it('blocks platform admin from store agent workbench', () => {
    useAuthStore.setState({
      status: 'authenticated',
      user: { id: 'p-1', username: 'platform_admin', platform_role: 'PLATFORM_ADMIN' },
      stores: [],
      selectedStoreId: null,
    });
    renderPage();
    expect(screen.getByText('平台管理员不进入店铺 Agent 任务')).toBeTruthy();
    expect(agentMock.listRuns).not.toHaveBeenCalled();
  });
});
