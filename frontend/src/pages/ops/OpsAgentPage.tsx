import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeftOutlined,
  CloseOutlined,
  HistoryOutlined,
  PlusOutlined,
  ReloadOutlined,
  RobotOutlined,
  SearchOutlined,
  SendOutlined,
  StopOutlined,
  UserOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Avatar,
  Button,
  Card,
  Col,
  Drawer,
  Empty,
  Input,
  Popconfirm,
  Popover,
  Progress,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Tooltip,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useSearchParams } from 'react-router-dom';
import {
  agentApi,
  type RunApprovalRef,
  type RunCheckpoint,
  type RunModelCall,
  type RunSummary,
  type RunToolCall,
  type RunTraceData,
} from '@/api/agent';
import { errorMessage } from '@/api/errors';
import { newUuid7 } from '@/api/ids';
import type { RunDetail } from '@/api/types';
import { isPlatformAdmin } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { useRunEvents } from '@/sse/useRunEvents';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { AgentMarkdown } from './components/AgentMarkdown';
import {
  RUN_STATUS_LABELS,
  executionModeLabel,
  formatDateTime,
  formatJson,
  formatLatency,
  formatMicrocents,
  isTerminalStatus,
  runStatusColor,
  runStatusLabel,
} from './agentUtils';

type ModeChoice = 'AUTO' | 'SINGLE' | 'MULTI';

const PAGE_SIZE = 30;

interface ConversationEntry {
  key: string;
  conversationId: string | null;
  runId: string;
  title: string;
  turnCount: number;
  latestStatus: string;
  latestCreatedAt: string;
}

const QUICK_PROMPTS = [
  {
    label: '库存补货诊断',
    desc: '排查低库存与缺货预警 SKU',
    goal: '检查本店当前低库存与缺货预警 SKU，汇总销量与可售天数，给出补货建议草案（涉及采购请走审批）。',
  },
  {
    label: '商品合规检查',
    desc: '扫描草稿与待优化商品风险',
    goal: '排查本店近期商品草稿或待优化商品的合规风险，说明问题与修改建议。',
  },
  {
    label: '广告异常分析',
    desc: '识别 ROI 波动与异常投放',
    goal: '分析本店近期广告活动异常发现与 ROI 波动，给出暂停或调预算建议草案。',
  },
  {
    label: '客服工单研判',
    desc: '梳理待处理工单与高频问题',
    goal: '查看本店当前待处理的客服工单，梳理高频问题与优先处理建议。',
  },
  {
    label: '跨域综合巡检',
    desc: '联动库存、异常与广告出方案',
    goal: '请同时评估本店库存预警、异常订单与广告活动表现，汇总优先级与待审批行动计划。',
  },
];

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...Object.entries(RUN_STATUS_LABELS).map(([value, label]) => ({ value, label })),
];

function statusDotColor(status?: string | null): string {
  switch (status) {
    case 'SUCCEEDED':
      return '#16a34a';
    case 'FAILED':
      return '#dc2626';
    case 'MANUAL':
    case 'WAITING_APPROVAL':
    case 'WAITING_CONFIRMATION':
      return '#d97706';
    case 'RUNNING':
    case 'PENDING':
    case 'RESUMING':
    case 'VERIFYING':
      return '#2563eb';
    default:
      return '#a1a1aa';
  }
}

function groupRunsIntoConversations(runs: RunSummary[]): ConversationEntry[] {
  const map = new Map<string, ConversationEntry>();
  const ordered = [...runs].sort((a, b) => {
    const ta = a.created_at ? new Date(a.created_at).getTime() : 0;
    const tb = b.created_at ? new Date(b.created_at).getTime() : 0;
    return tb - ta;
  });

  for (const run of ordered) {
    if (run.parent_run_id) continue;
    const convId = run.conversation_id || null;
    const key = convId ? `conv:${convId}` : `run:${run.run_id}`;
    const existing = map.get(key);
    if (!existing) {
      map.set(key, {
        key,
        conversationId: convId,
        runId: run.run_id,
        title: run.goal || run.run_id,
        turnCount: 1,
        latestStatus: run.status,
        latestCreatedAt: run.created_at || '',
      });
    } else {
      existing.turnCount += 1;
      // Keep the earliest user goal as the conversation title so the topic stays recognizable.
      if (run.goal) existing.title = run.goal;
    }
  }
  return Array.from(map.values());
}

function groupByDate(items: ConversationEntry[]): Array<{ label: string; items: ConversationEntry[] }> {
  const now = new Date();
  const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const startOfWeek = startOfToday - 6 * 24 * 3600 * 1000;
  const groups: Record<string, ConversationEntry[]> = { 今天: [], 近7天: [], 更早: [] };
  for (const item of items) {
    const ts = item.latestCreatedAt ? new Date(item.latestCreatedAt).getTime() : 0;
    if (ts >= startOfToday) groups['今天'].push(item);
    else if (ts >= startOfWeek) groups['近7天'].push(item);
    else groups['更早'].push(item);
  }
  return Object.entries(groups)
    .filter(([, list]) => list.length > 0)
    .map(([label, list]) => ({ label, items: list }));
}

function asString(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

function asStringList(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.map((item) => (typeof item === 'string' ? item : String(item))).filter(Boolean);
}

function TurnBubble({
  runId,
  initialGoal,
  isLatestTurn,
  onStatusChange,
  onRetryGoal,
}: {
  runId: string;
  initialGoal?: string;
  isLatestTurn: boolean;
  onStatusChange: () => void;
  onRetryGoal: (goal: string) => void;
}) {
  const [detail, setDetail] = useState<RunDetail | null>(null);
  const [trace, setTrace] = useState<RunTraceData | null>(null);
  const [checkpoints, setCheckpoints] = useState<RunCheckpoint[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [traceOpen, setTraceOpen] = useState(false);
  const [actionBusy, setActionBusy] = useState<'cancel' | null>(null);
  const [elapsedSec, setElapsedSec] = useState(0);
  const startedAtRef = useRef<number>(Date.now());

  const onStatusChangeRef = useRef(onStatusChange);
  onStatusChangeRef.current = onStatusChange;
  const lastSyncedKeyRef = useRef<string>('');
  const lastReportedStatusRef = useRef<string>('');

  // Only keep at most ONE live SSE connection open (for the latest non-terminal turn)
  // so multi-turn threads never exhaust the browser's HTTP/1.1 connection pool.
  const knownTerminal = Boolean(detail?.status && isTerminalStatus(detail.status));
  const stream = useRunEvents(isLatestTurn && !knownTerminal ? runId : undefined);

  const loadRun = useCallback(
    async (signal?: AbortSignal) => {
      setLoading(true);
      setLoadError(null);
      try {
        const nextDetail = await agentApi.getRun(runId, { signal });
        if (signal?.aborted) return;
        setDetail(nextDetail);
      } catch (err) {
        if (signal?.aborted) return;
        setLoadError(errorMessage(err));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [runId],
  );

  const loadTrace = useCallback(async () => {
    try {
      const [nextTrace, nextCheckpoints] = await Promise.all([
        agentApi.getTrace(runId),
        agentApi.getCheckpoints(runId).catch(() => ({ items: [] })),
      ]);
      setTrace(nextTrace);
      setCheckpoints(nextCheckpoints.items ?? []);
    } catch {
      // drawer handles empty gracefully
    }
  }, [runId]);

  useEffect(() => {
    lastSyncedKeyRef.current = '';
    lastReportedStatusRef.current = '';
    startedAtRef.current = Date.now();
    setElapsedSec(0);
    setDetail(null);
    setTrace(null);
    setCheckpoints([]);
    setTraceOpen(false);
    const controller = new AbortController();
    void loadRun(controller.signal);
    return () => controller.abort();
  }, [loadRun]);

  useEffect(() => {
    if (stream.state.lastSeq === 0) return;
    const key = `${runId}:${stream.state.lastSeq}:${stream.state.status}`;
    if (lastSyncedKeyRef.current === key) return;
    lastSyncedKeyRef.current = key;
    void loadRun();
    if (stream.state.status !== lastReportedStatusRef.current) {
      lastReportedStatusRef.current = stream.state.status;
      onStatusChangeRef.current();
    }
  }, [loadRun, runId, stream.state.lastSeq, stream.state.status]);

  useEffect(() => {
    if (traceOpen && !trace) void loadTrace();
  }, [loadTrace, trace, traceOpen]);

  const activeStatus = knownTerminal
    ? (detail?.status ?? 'SUCCEEDED')
    : stream.state.status !== 'UNKNOWN'
      ? stream.state.status
      : (detail?.status ?? 'PENDING');
  const activeProgress =
    stream.state.progress > 0 ? stream.state.progress : (detail?.progress ?? 0);
  const terminal = isTerminalStatus(activeStatus);

  // Tick elapsed timer & gently poll status while active so the UI never looks frozen.
  useEffect(() => {
    if (terminal || activeStatus === 'WAITING_APPROVAL' || activeStatus === 'WAITING_CONFIRMATION') {
      return undefined;
    }
    const tick = setInterval(() => {
      setElapsedSec(Math.max(0, Math.floor((Date.now() - startedAtRef.current) / 1000)));
    }, 1000);
    const poll = setInterval(() => {
      void loadRun();
    }, 2500);
    return () => {
      clearInterval(tick);
      clearInterval(poll);
    };
  }, [activeStatus, loadRun, terminal]);

  const liveStepLabel =
    activeStatus === 'WAITING_APPROVAL' || activeStatus === 'WAITING_CONFIRMATION'
      ? '需要你确认/审批后才能继续执行'
      : stream.state.lastToolName
        ? `正在调用工具：${stream.state.lastToolName}…`
        : stream.state.currentNode && stream.state.currentNode !== 'completed'
          ? `正在执行：${stream.state.currentNode}…`
          : '正在思考并查询店铺数据…';

  const resultSummary = (detail?.result_summary ?? {}) as Record<string, unknown>;
  const routing = (resultSummary.routing ?? {}) as Record<string, unknown>;
  const finalResponse =
    asString(resultSummary.content) ??
    asString(resultSummary.final_response) ??
    asString(resultSummary.answer) ??
    asString(resultSummary.summary) ??
    asString(resultSummary.message);
  const reviewObj = resultSummary.review as Record<string, unknown> | undefined;
  const warnings = Array.from(
    new Set([
      ...asStringList(resultSummary.warnings),
      ...asStringList(resultSummary.soft_warnings),
      ...asStringList(reviewObj?.warnings),
    ]),
  );
  const approvals: RunApprovalRef[] = trace?.approvals?.length
    ? trace.approvals
    : ((detail?.approvals as RunApprovalRef[] | undefined) ?? []);

  const handleCancel = async () => {
    setActionBusy('cancel');
    try {
      const res = await agentApi.cancelRun(runId);
      void message.info(res.message || `已更新为 ${runStatusLabel(res.status)}`);
      await Promise.all([stream.refresh(), loadRun()]);
      onStatusChangeRef.current();
    } catch (err) {
      void message.error(errorMessage(err));
    } finally {
      setActionBusy(null);
    }
  };

  const handleRetry = () => {
    const goalText = detail?.goal || initialGoal;
    if (goalText) onRetryGoal(goalText);
    else void loadRun();
  };

  const toolColumns: ColumnsType<RunToolCall> = [
    { title: '步', dataIndex: 'step_no', key: 'step_no', width: 48 },
    {
      title: '工具',
      dataIndex: 'tool_name',
      key: 'tool_name',
      render: (v) => <Typography.Text code style={{ fontSize: 12 }}>{v || '—'}</Typography.Text>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 96,
      render: (v) => (
        <Tag color={v === 'OK' ? 'success' : v === 'FAILED' || v === 'REJECTED' ? 'error' : 'default'}>
          {v || '—'}
        </Tag>
      ),
    },
    { title: '耗时', dataIndex: 'duration_ms', key: 'duration_ms', width: 84, render: (v) => formatLatency(v) },
  ];

  const modelColumns: ColumnsType<RunModelCall> = [
    { title: '步', dataIndex: 'step_no', key: 'step_no', width: 48 },
    { title: '模型', dataIndex: 'model', key: 'model', render: (v) => v || '—' },
    { title: 'Token', key: 'tokens', width: 110, render: (_, r) => `${r.input_tokens ?? 0} / ${r.output_tokens ?? 0}` },
    { title: '成本', dataIndex: 'cost_microcents', key: 'cost_microcents', width: 90, render: (v) => formatMicrocents(v) },
    { title: '耗时', dataIndex: 'latency_ms', key: 'latency_ms', width: 84, render: (v) => formatLatency(v) },
  ];

  return (
    <Space direction="vertical" size={14} style={{ width: '100%' }}>
      {loadError ? (
        <Alert
          type="error"
          showIcon
          message="加载本轮回答失败"
          description={loadError}
          action={<Button size="small" onClick={() => void loadRun()}>重试</Button>}
        />
      ) : null}

      {/* User bubble */}
      <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10 }}>
        <div
          style={{
            maxWidth: '78%',
            background: '#0a0a0a',
            color: '#ffffff',
            padding: '10px 14px',
            borderRadius: '14px 4px 14px 14px',
            fontSize: 14,
            lineHeight: 1.6,
            whiteSpace: 'pre-wrap',
          }}
        >
          {detail?.goal || initialGoal || '正在读取问题…'}
        </div>
        <Avatar size={30} icon={<UserOutlined />} style={{ flexShrink: 0, background: '#f4f4f5', color: '#18181b' }} />
      </div>

      {/* Agent clean answer bubble */}
      <div style={{ display: 'flex', alignItems: 'flex-start', gap: 10 }}>
        <Avatar size={30} icon={<RobotOutlined />} style={{ flexShrink: 0, background: '#0a0a0a', color: '#ffffff' }} />
        <div style={{ flex: 1, minWidth: 0 }}>
          {loading && !detail ? (
            <Card size="small" style={{ borderRadius: '4px 14px 14px 14px' }}>
              <Spin size="small" /> <Typography.Text type="secondary" style={{ marginLeft: 8 }}>正在加载回答…</Typography.Text>
            </Card>
          ) : !terminal ? (
            <Card size="small" style={{ borderRadius: '4px 14px 14px 14px' }}>
              <Space direction="vertical" size={10} style={{ width: '100%' }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                  <Space size={8}>
                    <Spin size="small" />
                    <Typography.Text strong style={{ fontSize: 13 }}>
                      {liveStepLabel}
                    </Typography.Text>
                    {elapsedSec > 0 && activeStatus !== 'WAITING_APPROVAL' && activeStatus !== 'WAITING_CONFIRMATION' ? (
                      <Typography.Text type="secondary" className="tabular-nums" style={{ fontSize: 12 }}>
                        {elapsedSec}s
                      </Typography.Text>
                    ) : null}
                  </Space>
                  <Popconfirm title="确认取消当前任务？" okText="取消" cancelText="保留" onConfirm={() => void handleCancel()}>
                    <Button size="small" type="text" danger icon={<StopOutlined />} loading={actionBusy === 'cancel'}>
                      停止
                    </Button>
                  </Popconfirm>
                </div>
                <Progress
                  percent={Math.max(activeProgress, 12)}
                  status={
                    activeStatus === 'WAITING_APPROVAL' || activeStatus === 'WAITING_CONFIRMATION'
                      ? 'normal'
                      : 'active'
                  }
                  showInfo={false}
                  size="small"
                  strokeColor="#0a0a0a"
                />
                {approvals.length > 0 && (activeStatus === 'WAITING_APPROVAL' || activeStatus === 'WAITING_CONFIRMATION') ? (
                  <Space wrap>
                    {approvals.map((ref) => (
                      <Link key={ref.approval_id} to={`/ops/approvals/${encodeURIComponent(ref.approval_id)}`}>
                        <Button type="primary" size="small">
                          前往审批 {ref.tool_name ? `(${ref.tool_name})` : ''}
                        </Button>
                      </Link>
                    ))}
                  </Space>
                ) : null}
              </Space>
            </Card>
          ) : activeStatus === 'FAILED' ? (
            <Alert
              type="error"
              showIcon
              message="这次没能成功完成"
              description={detail?.error_message || detail?.terminal_reason || '执行过程中出现异常，你可以重试。'}
              action={
                <Button size="small" type="primary" danger icon={<ReloadOutlined />} onClick={handleRetry}>
                  重试
                </Button>
              }
            />
          ) : activeStatus === 'MANUAL' ? (
            <Alert
              type="warning"
              showIcon
              icon={<WarningOutlined />}
              message="需要人工确认或处理"
              description={detail?.terminal_reason || detail?.error_message || '当前任务暂未自动完成，请检查审批单或稍后重试。'}
              action={
                <Button size="small" icon={<ReloadOutlined />} onClick={handleRetry}>
                  重试
                </Button>
              }
            />
          ) : activeStatus === 'CANCELLED' ? (
            <Alert
              type="info"
              showIcon
              message="已取消"
              action={
                <Button size="small" icon={<ReloadOutlined />} onClick={handleRetry}>
                  重新发送
                </Button>
              }
            />
          ) : finalResponse ? (
            <Card size="small" style={{ borderRadius: '4px 14px 14px 14px' }}>
              <AgentMarkdown content={finalResponse} />
              {warnings.length > 0 ? (
                <Alert
                  type="warning"
                  showIcon
                  message="提示（仅供参考）"
                  description={warnings.join('；')}
                  style={{ marginTop: 12 }}
                />
              ) : null}
            </Card>
          ) : (
            <Alert
              type="warning"
              showIcon
              message="暂时没有获取到有效回答"
              description="可能是网络波动或模型未返回内容，建议重试一次。"
              action={
                <Button size="small" type="primary" icon={<ReloadOutlined />} onClick={handleRetry}>
                  重试
                </Button>
              }
            />
          )}

          <div style={{ display: 'flex', alignItems: 'center', gap: 12, marginTop: 4, fontSize: 12, color: '#71717a' }}>
            {terminal ? (
              <Button
                type="text"
                size="small"
                icon={<ReloadOutlined />}
                onClick={handleRetry}
                style={{ fontSize: 12, color: '#71717a', paddingInline: 4 }}
              >
                重试
              </Button>
            ) : null}
            <Button
              type="text"
              size="small"
              onClick={() => setTraceOpen(true)}
              style={{ fontSize: 12, color: '#71717a', paddingInline: 4 }}
            >
              执行详情
            </Button>
            <Link to={`/ops/agent/runs/${encodeURIComponent(runId)}`} style={{ fontSize: 12, color: '#71717a' }}>
              完整轨迹
            </Link>
          </div>
        </div>
      </div>

      <Drawer title="执行详情" open={traceOpen} onClose={() => setTraceOpen(false)} width={640}>
        <Space direction="vertical" size={14} style={{ width: '100%' }}>
          <Space wrap>
            <Tag color={runStatusColor(activeStatus)}>{runStatusLabel(activeStatus)}</Tag>
            {detail?.execution_mode ? <Tag>{executionModeLabel(detail.execution_mode)}</Tag> : null}
            {detail?.trace_id ? <Typography.Text copyable type="secondary" style={{ fontSize: 12 }}>{detail.trace_id}</Typography.Text> : null}
          </Space>
          <div style={{ fontSize: 12, color: '#52525b', display: 'flex', gap: 16, flexWrap: 'wrap' }}>
            <span>Tokens: {trace?.totals?.input_tokens ?? detail?.token_input ?? 0} 入 / {trace?.totals?.output_tokens ?? detail?.token_output ?? 0} 出</span>
            <span>成本: {formatMicrocents(trace?.totals?.cost_microcents ?? detail?.cost_microcents ?? 0)}</span>
            <span>耗时: {formatLatency(trace?.totals?.latency_ms)}</span>
            {asString(routing.routing_reason) ? <span>路由: {asString(routing.routing_reason)}</span> : null}
          </div>
          <Tabs
            size="small"
            items={[
              {
                key: 'tools',
                label: `工具调用 (${trace?.tool_calls?.length ?? 0})`,
                children: (
                  <Table<RunToolCall>
                    size="small"
                    rowKey={(r) => r.call_id || `${r.step_no}-${r.tool_name}-${r.created_at ?? ''}`}
                    columns={toolColumns}
                    dataSource={trace?.tool_calls ?? []}
                    pagination={false}
                    expandable={{
                      expandedRowRender: (r) => (
                        <pre style={{ fontSize: 11, margin: 0, maxHeight: 200, overflow: 'auto' }}>
                          {formatJson({ args: r.args_json_redacted, result: r.result_json_redacted })}
                        </pre>
                      ),
                    }}
                  />
                ),
              },
              {
                key: 'models',
                label: `模型调用 (${trace?.model_calls?.length ?? 0})`,
                children: (
                  <Table<RunModelCall>
                    size="small"
                    rowKey={(r) => `${r.step_no}-${r.purpose ?? ''}-${r.created_at ?? ''}`}
                    columns={modelColumns}
                    dataSource={trace?.model_calls ?? []}
                    pagination={false}
                  />
                ),
              },
              {
                key: 'checkpoints',
                label: `检查点 (${checkpoints.length})`,
                children: (
                  <Table<RunCheckpoint>
                    size="small"
                    rowKey={(r) => String(r.version)}
                    pagination={false}
                    dataSource={checkpoints}
                    columns={[
                      { title: '版本', dataIndex: 'version', key: 'version', width: 64 },
                      { title: '节点', dataIndex: 'node', key: 'node' },
                      { title: '审批', dataIndex: 'approval_id', key: 'approval_id', render: (id?: string | null) => id ? <Link to={`/ops/approvals/${id}`}>{id}</Link> : '—' },
                      { title: '时间', dataIndex: 'created_at', key: 'created_at', render: (v) => formatDateTime(v) },
                    ]}
                  />
                ),
              },
            ]}
          />
        </Space>
      </Drawer>
    </Space>
  );
}

export function OpsAgentPage() {
  usePageTitle('Agent 工作台 - ShopOps 运营端', '支持多轮连续追问的智能运营工作台。');
  const [searchParams, setSearchParams] = useSearchParams();
  const user = useAuthStore((state) => state.user);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const selectedConversationId = searchParams.get('conversation_id') || null;
  const selectedRunId = searchParams.get('run_id') || null;
  const hasActiveThread = Boolean(selectedConversationId || selectedRunId);

  const [goal, setGoal] = useState('');
  const [mode, setMode] = useState<ModeChoice>('AUTO');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);

  const [railOpen, setRailOpen] = useState(false);
  const [allRuns, setAllRuns] = useState<RunSummary[]>([]);
  const [totalRuns, setTotalRuns] = useState(0);
  const [page, setPage] = useState(1);
  const [statusFilter, setStatusFilter] = useState<string>('');
  const [searchText, setSearchText] = useState('');
  const [loadingList, setLoadingList] = useState(false);

  const [threadRuns, setThreadRuns] = useState<Array<{ run_id: string; goal?: string; legacy?: boolean }>>([]);
  const [loadingThread, setLoadingThread] = useState(false);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  const openThread = useCallback(
    (entry: { conversationId: string | null; runId?: string | null }) => {
      setSearchParams((prev) => {
        const next = new URLSearchParams(prev);
        next.delete('conversation_id');
        next.delete('run_id');
        if (entry.conversationId) {
          next.set('conversation_id', entry.conversationId);
        } else if (entry.runId) {
          next.set('run_id', entry.runId);
        }
        return next;
      });
      setRailOpen(false);
    },
    [setSearchParams],
  );

  const startNewChat = useCallback(() => {
    setSearchParams((prev) => {
      const next = new URLSearchParams(prev);
      next.delete('conversation_id');
      next.delete('run_id');
      return next;
    });
    setThreadRuns([]);
    setRailOpen(false);
  }, [setSearchParams]);

  const fetchRuns = useCallback(
    async (targetPage = 1, append = false, signal?: AbortSignal) => {
      if (platformAdmin || !selectedStoreId) {
        setAllRuns([]);
        setTotalRuns(0);
        return;
      }
      setLoadingList(true);
      try {
        const res = await agentApi.listRuns(
          {
            store_id: selectedStoreId,
            status: statusFilter || undefined,
            page: targetPage,
            page_size: PAGE_SIZE,
          },
          signal,
        );
        const nextItems = res.items ?? [];
        setAllRuns((prev) => {
          if (!append) return nextItems;
          const seen = new Set(prev.map((item) => item.run_id));
          return [...prev, ...nextItems.filter((item) => !seen.has(item.run_id))];
        });
        setTotalRuns(res.total ?? 0);
        setPage(targetPage);
      } catch {
        // keep UI usable
      } finally {
        if (!signal?.aborted) setLoadingList(false);
      }
    },
    [platformAdmin, selectedStoreId, statusFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void fetchRuns(1, false, controller.signal);
    return () => controller.abort();
  }, [fetchRuns]);

  // Load all turns belonging to the active conversation (or single legacy run).
  useEffect(() => {
    if (platformAdmin || !selectedStoreId) {
      setThreadRuns([]);
      return;
    }
    if (selectedConversationId) {
      const controller = new AbortController();
      setLoadingThread(true);
      void agentApi
        .listRuns(
          { store_id: selectedStoreId, conversation_id: selectedConversationId, page: 1, page_size: 50 },
          controller.signal,
        )
        .then((res) => {
          if (controller.signal.aborted) return;
          const ordered = [...(res.items ?? [])]
            .filter((item) => !item.parent_run_id && (!item.conversation_id || item.conversation_id === selectedConversationId))
            .sort((a, b) => {
              const ta = a.created_at ? new Date(a.created_at).getTime() : 0;
              const tb = b.created_at ? new Date(b.created_at).getTime() : 0;
              return ta - tb;
            })
            .map((item) => ({ run_id: item.run_id, goal: item.goal }));
          if (ordered.length > 0) {
            setThreadRuns((prev) => {
              const seen = new Set(ordered.map((t) => t.run_id));
              const pendingOptimistic = prev.filter((t) => !seen.has(t.run_id));
              return [...ordered, ...pendingOptimistic];
            });
          }
        })
        .catch(() => {
          // keep optimistically added turns visible
        })
        .finally(() => {
          if (!controller.signal.aborted) setLoadingThread(false);
        });
      return () => controller.abort();
    }
    if (selectedRunId) {
      setThreadRuns((prev) =>
        prev.some((t) => t.run_id === selectedRunId)
          ? prev
          : [{ run_id: selectedRunId, legacy: true }],
      );
      return;
    }
    setThreadRuns([]);
  }, [platformAdmin, selectedConversationId, selectedRunId, selectedStoreId]);

  useEffect(() => {
    if (threadRuns.length > 0) {
      bottomRef.current?.scrollIntoView?.({ behavior: 'smooth', block: 'end' });
    }
  }, [threadRuns.length]);

  const handleSubmit = useCallback(
    async (overrideGoal?: string) => {
      const trimmed = (overrideGoal ?? goal).trim();
      if (!selectedStoreId) {
        setSubmitError('请先在顶部选择店铺。');
        return;
      }
      if (!trimmed) {
        setSubmitError('请输入你想问的店铺问题。');
        return;
      }
      const conversationId = selectedConversationId || newUuid7();
      setSubmitting(true);
      setSubmitError(null);
      try {
        const created = await agentApi.createRun({
          store_id: selectedStoreId,
          conversation_id: conversationId,
          goal: trimmed,
          execution_mode: mode === 'AUTO' ? undefined : mode,
        });
        if (!overrideGoal) setGoal('');
        setThreadRuns((prev) => {
          // Preserve legacy single-run bubble on screen when continuing from an older run without conversation_id.
          if (prev.some((t) => t.run_id === created.run_id)) return prev;
          return [...prev, { run_id: created.run_id, goal: trimmed }];
        });
        if (!selectedConversationId) {
          openThread({ conversationId });
        }
        void fetchRuns(1, false);
      } catch (err) {
        setSubmitError(errorMessage(err));
      } finally {
        setSubmitting(false);
      }
    },
    [fetchRuns, goal, mode, openThread, selectedConversationId, selectedStoreId],
  );

  const conversations = useMemo(() => groupRunsIntoConversations(allRuns), [allRuns]);

  const visibleGroups = useMemo(() => {
    const q = searchText.trim().toLowerCase();
    const filtered = q
      ? conversations.filter((item) => item.title.toLowerCase().includes(q))
      : conversations;
    return groupByDate(filtered);
  }, [conversations, searchText]);

  const hasMore = allRuns.length < totalRuns;

  if (platformAdmin) {
    return (
      <Alert
        type="warning"
        showIcon
        message="平台管理员不进入店铺 Agent 任务"
        description="请切换到 Trace 查询或评测页面查看全局观测信息。"
      />
    );
  }

  const historyContent = (
    <div style={{ width: 300, maxHeight: 420, display: 'flex', flexDirection: 'column' }}>
      <div style={{ paddingBottom: 8, borderBottom: '1px solid #f0f0f0', display: 'flex', flexDirection: 'column', gap: 8 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 6 }}>
          <Typography.Text strong style={{ fontSize: 13 }}>
            历史会话（{conversations.length}）
          </Typography.Text>
          <Button
            type="text"
            size="small"
            aria-label="收起历史会话"
            icon={<CloseOutlined />}
            onClick={() => setRailOpen(false)}
          />
        </div>
        <Input
          size="small"
          allowClear
          prefix={<SearchOutlined style={{ color: '#a1a1aa' }} />}
          placeholder="搜索会话…"
          value={searchText}
          onChange={(e) => setSearchText(e.target.value)}
        />
        <div style={{ display: 'flex', gap: 6 }}>
          <Select
            size="small"
            aria-label="筛选任务状态"
            value={statusFilter}
            onChange={setStatusFilter}
            options={STATUS_OPTIONS}
            style={{ flex: 1 }}
          />
          <Button size="small" icon={<ReloadOutlined />} loading={loadingList} onClick={() => void fetchRuns(1, false)} />
        </div>
      </div>

      <div
        style={{ flex: 1, minHeight: 0, maxHeight: 280, overflowY: 'auto', paddingTop: 6, scrollbarWidth: 'thin' }}
        onScroll={(event) => {
          if (loadingList || !hasMore) return;
          const el = event.currentTarget;
          if (el.scrollHeight - el.scrollTop - el.clientHeight < 36) {
            void fetchRuns(page + 1, true);
          }
        }}
      >
        {visibleGroups.length === 0 ? (
          <div style={{ paddingBlock: 32 }}>
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={loadingList ? '加载中…' : '暂无会话'} />
          </div>
        ) : (
          visibleGroups.map((group) => (
            <div key={group.label} style={{ marginBottom: 10 }}>
              <div style={{ fontSize: 11, color: '#71717a', padding: '4px 8px', fontWeight: 500 }}>
                {group.label}
              </div>
              {group.items.map((item) => {
                const active =
                  (item.conversationId && item.conversationId === selectedConversationId) ||
                  (!item.conversationId && item.runId === selectedRunId);
                return (
                  <button
                    key={item.key}
                    type="button"
                    className={`shopops-agent-run-item ${active ? 'is-active' : ''}`}
                    onClick={() => openThread({ conversationId: item.conversationId, runId: item.runId })}
                    title={item.title}
                  >
                    <span
                      className="shopops-agent-status-dot"
                      style={{ background: statusDotColor(item.latestStatus) }}
                    />
                    <span
                      style={{
                        flex: 1,
                        minWidth: 0,
                        fontSize: 12.5,
                        color: '#18181b',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                        whiteSpace: 'nowrap',
                      }}
                    >
                      {item.title}
                    </span>
                    {item.turnCount > 1 ? (
                      <Typography.Text type="secondary" style={{ fontSize: 11, flexShrink: 0 }}>
                        {item.turnCount}轮
                      </Typography.Text>
                    ) : null}
                  </button>
                );
              })}
            </div>
          ))
        )}
        {hasMore ? (
          <div style={{ textAlign: 'center', paddingBlock: 6, fontSize: 11.5, color: '#71717a' }}>
            {loadingList ? '正在加载更多…' : `下滑加载更多（还有 ${totalRuns - allRuns.length} 条）`}
          </div>
        ) : null}
      </div>
    </div>
  );

  return (
    <div className="shopops-agent-workspace">
      <section className="shopops-agent-main">
        {/* Compact single-row top bar */}
        <div
          style={{
            flexShrink: 0,
            height: 48,
            paddingInline: 14,
            borderBottom: '1px solid #f0f0f0',
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 8,
          }}
        >
          <Space size={6}>
            {hasActiveThread ? (
              <Button size="small" icon={<ArrowLeftOutlined />} onClick={startNewChat}>
                返回
              </Button>
            ) : null}
            <Popover
              open={railOpen}
              onOpenChange={setRailOpen}
              trigger="click"
              placement="bottomLeft"
              arrow={false}
              content={historyContent}
            >
              <Button size="small" icon={<HistoryOutlined />}>
                历史{conversations.length > 0 ? ` (${conversations.length})` : ''}
              </Button>
            </Popover>
            <Button size="small" icon={<PlusOutlined />} onClick={startNewChat}>
              新对话
            </Button>
          </Space>
          {hasActiveThread ? (
            <Tooltip title="关闭当前会话">
              <Button
                size="small"
                type="text"
                aria-label="关闭当前会话"
                icon={<CloseOutlined />}
                onClick={startNewChat}
              />
            </Tooltip>
          ) : null}
        </div>

        {hasActiveThread ? (
          <div className="shopops-agent-stream">
            <Space direction="vertical" size={24} style={{ width: '100%', maxWidth: 860, margin: '0 auto' }}>
              {loadingThread && threadRuns.length === 0 ? (
                <div style={{ textAlign: 'center', paddingBlock: 60 }}>
                  <Spin tip="正在加载对话记录…" />
                </div>
              ) : null}
              {threadRuns.map((turn, idx) => (
                <div key={turn.run_id}>
                  {idx > 0 && threadRuns[idx - 1]?.legacy && !turn.legacy ? (
                    <Alert
                      type="info"
                      showIcon
                      message="上一条为旧版单次记录（无会话 ID），从本轮起已开启新会话连续记忆。"
                      style={{ marginBottom: 14 }}
                    />
                  ) : null}
                  <TurnBubble
                    runId={turn.run_id}
                    initialGoal={turn.goal}
                    isLatestTurn={idx === threadRuns.length - 1}
                    onStatusChange={() => void fetchRuns(1, false)}
                    onRetryGoal={(retryGoal) => void handleSubmit(retryGoal)}
                  />
                </div>
              ))}
              <div ref={bottomRef} />
            </Space>
          </div>
        ) : (
          <div
            className="shopops-agent-stream"
            style={{ display: 'flex', flexDirection: 'column', justifyContent: 'center', alignItems: 'center' }}
          >
            <div style={{ maxWidth: 640, width: '100%' }}>
              <div style={{ textAlign: 'center', marginBottom: 24 }}>
                <Avatar size={42} icon={<RobotOutlined />} style={{ background: '#0a0a0a', color: '#ffffff', marginBottom: 10 }} />
                <Typography.Title level={4} style={{ margin: '0 0 6px' }}>
                  有什么可以帮你的？
                </Typography.Title>
                <Typography.Text type="secondary" style={{ fontSize: 13 }}>
                  支持多轮连续追问；直接输入问题即可获得店铺分析结果，修改数据的操作会先请你确认。
                </Typography.Text>
              </div>
              {!selectedStoreId ? (
                <Alert type="info" showIcon message="请先在顶部选择一个店铺后再开始对话。" style={{ marginBottom: 14 }} />
              ) : null}
              <Row gutter={[10, 10]}>
                {QUICK_PROMPTS.map((preset) => (
                  <Col key={preset.label} xs={24} sm={12}>
                    <Card
                      hoverable
                      size="small"
                      onClick={() => setGoal(preset.goal)}
                      style={{ height: '100%', cursor: 'pointer' }}
                    >
                      <div style={{ fontWeight: 500, fontSize: 13, color: '#0a0a0a' }}>{preset.label}</div>
                      <div style={{ fontSize: 12, color: '#71717a', marginTop: 2 }}>{preset.desc}</div>
                    </Card>
                  </Col>
                ))}
              </Row>
            </div>
          </div>
        )}

        {/* Anchored clean composer */}
        <div className="shopops-agent-composer">
          {submitError ? (
            <Alert type="error" showIcon message={submitError} closable onClose={() => setSubmitError(null)} style={{ marginBottom: 8 }} />
          ) : null}
          <div
            style={{
              maxWidth: 860,
              margin: '0 auto',
              border: '1px solid #d4d4d8',
              borderRadius: 12,
              padding: '8px 12px',
              background: '#fafafa',
            }}
          >
            <Input.TextArea
              variant="borderless"
              autoSize={{ minRows: 1, maxRows: 4 }}
              value={goal}
              onChange={(event) => setGoal(event.target.value)}
              disabled={!selectedStoreId || submitting}
              placeholder={
                hasActiveThread
                  ? '继续追问，例如“把上面第二个商品补货 50 件”或“按库存从少到多排序”…'
                  : '输入你想问的店铺问题，按 Enter 发送（Shift+Enter 换行）...'
              }
              style={{ padding: 0, background: 'transparent', fontSize: 14 }}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
                  event.preventDefault();
                  void handleSubmit();
                }
              }}
            />
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 8, gap: 8, flexWrap: 'wrap' }}>
              <Segmented<ModeChoice>
                size="small"
                value={mode}
                onChange={setMode}
                options={[
                  { label: '自动', value: 'AUTO' },
                  { label: '单专家', value: 'SINGLE' },
                  { label: '多专家', value: 'MULTI' },
                ]}
              />
              <Button
                type="primary"
                icon={<SendOutlined />}
                loading={submitting}
                disabled={!selectedStoreId}
                onClick={() => void handleSubmit()}
              >
                发送
              </Button>
            </div>
          </div>
        </div>
      </section>
    </div>
  );
}
