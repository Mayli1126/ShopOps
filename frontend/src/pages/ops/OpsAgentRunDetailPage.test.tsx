import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { OpsAgentRunDetailPage } from './OpsAgentRunDetailPage';

vi.mock('@/api/agent', () => ({
  agentApi: {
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
      status: 'WAITING_APPROVAL',
      progress: 55,
      currentNode: 'wait_approval',
      lastSeq: 3,
      lastEventId: 'ev-3',
      toolCallCount: 1,
      lastToolName: 'create_purchase_order',
      waitingApprovalId: 'appr-1',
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

describe('OpsAgentRunDetailPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  afterEach(() => {
    cleanup();
  });

  it('renders routing info, soft warnings, child expert runs, and approval jump', async () => {
    agentMock.getRun.mockResolvedValue({
      run_id: 'run-1',
      trace_id: 'trace-1',
      store_id: 'store-1',
      user_id: 'u-1',
      goal: '综合巡检库存与广告',
      status: 'WAITING_APPROVAL',
      execution_mode: 'MULTI',
      current_node: 'wait_approval',
      progress: 55,
      result_summary: {
        final_response: '已生成补货草案，等待审批。',
        warnings: ['广告数据未与订单 GMV 对账，仅供参考'],
        routing: {
          execution_mode: 'MULTI',
          routing_reason: '涉及库存和广告两个领域',
          method: 'classifier',
          confidence: 0.92,
          domains: ['INVENTORY', 'ADS'],
        },
        children: [
          { run_id: 'child-1', agent_name: 'inventory_expert', status: 'SUCCEEDED' },
        ],
      },
      approvals: [{ approval_id: 'appr-1', tool_name: 'create_purchase_order', status: 'PENDING' }],
      token_input: 1200,
      token_output: 400,
      cost_microcents: 25000,
    } as never);
    agentMock.getTrace.mockResolvedValue({
      run_id: 'run-1',
      trace_id: 'trace-1',
      model_calls: [],
      tool_calls: [],
      approvals: [{ approval_id: 'appr-1', tool_name: 'create_purchase_order', status: 'PENDING' }],
      verifications: [],
      totals: { input_tokens: 1200, output_tokens: 400, cost_microcents: 25000, latency_ms: 1850 },
      failures: [],
    });
    agentMock.getCheckpoints.mockResolvedValue({
      items: [{ version: 1, node: 'wait_approval', approval_id: 'appr-1', created_at: '2026-12-30T10:00:00Z' }],
    });

    render(
      <MemoryRouter
        initialEntries={['/ops/agent/runs/run-1']}
        future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
      >
        <Routes>
          <Route path="/ops/agent/runs/:runId" element={<OpsAgentRunDetailPage />} />
          <Route path="/ops/approvals/:id" element={<div>approval-page</div>} />
        </Routes>
      </MemoryRouter>,
    );

    expect(await screen.findByText('综合巡检库存与广告')).toBeTruthy();
    expect(screen.getByText('涉及库存和广告两个领域')).toBeTruthy();
    expect(screen.getByText('广告数据未与订单 GMV 对账，仅供参考')).toBeTruthy();
    expect(screen.getByText('inventory_expert')).toBeTruthy();
    expect(screen.getByRole('button', { name: /处理审批 \(create_purchase_order\)/ })).toBeTruthy();
  });
});
