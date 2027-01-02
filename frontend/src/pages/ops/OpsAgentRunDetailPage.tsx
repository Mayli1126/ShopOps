import { useCallback, useEffect, useRef, useState } from 'react';
import {
  ArrowLeftOutlined,
  CheckCircleOutlined,
  CopyOutlined,
  PlayCircleOutlined,
  ReloadOutlined,
  StopOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Col,
  Descriptions,
  Empty,
  Popconfirm,
  Progress,
  Row,
  Space,
  Statistic,
  Table,
  Tabs,
  Tag,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { Link, useParams } from 'react-router-dom';
import {
  agentApi,
  type RunApprovalRef,
  type RunCheckpoint,
  type RunModelCall,
  type RunToolCall,
  type RunTraceData,
  type RunVerification,
} from '@/api/agent';
import { errorMessage } from '@/api/errors';
import type { RunDetail } from '@/api/types';
import { useRunEvents } from '@/sse/useRunEvents';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { AgentMarkdown } from './components/AgentMarkdown';
import {
  executionModeLabel,
  formatDateTime,
  formatJson,
  formatLatency,
  formatMicrocents,
  isTerminalStatus,
  runStatusColor,
  runStatusLabel,
} from './agentUtils';

interface ChildRunRef {
  run_id: string;
  parent_run_id?: string;
  agent_name?: string;
  execution_mode?: string;
  status?: string;
}

interface RoutingSummary {
  execution_mode?: string;
  routing_reason?: string | null;
  confidence?: number | null;
  domains?: string[];
  method?: string | null;
  classifier_called?: boolean;
  classifier_error?: string | null;
}

function asString(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

function asStringList(value: unknown): string[] {
  if (!Array.isArray(value)) return [];
  return value.map((item) => (typeof item === 'string' ? item : String(item))).filter(Boolean);
}

export function OpsAgentRunDetailPage() {
  const { runId } = useParams<{ runId: string }>();
  usePageTitle('Agent 任务详情 - ShopOps 运营端', '实时查看 Agent 执行进度、工具轨迹、检查点与审批跳转。');

  const stream = useRunEvents(runId);
  const [detail, setDetail] = useState<RunDetail | null>(null);
  const [trace, setTrace] = useState<RunTraceData | null>(null);
  const [checkpoints, setCheckpoints] = useState<RunCheckpoint[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [actionBusy, setActionBusy] = useState<'cancel' | 'resume' | null>(null);
  const lastSyncedKeyRef = useRef<string>('');

  const loadAll = useCallback(
    async (signal?: AbortSignal) => {
      if (!runId) return;
      setLoading(true);
      setLoadError(null);
      try {
        const [nextDetail, nextTrace, nextCheckpoints] = await Promise.all([
          agentApi.getRun(runId, { signal }),
          agentApi.getTrace(runId, signal).catch(() => null),
          agentApi.getCheckpoints(runId, signal).catch(() => ({ items: [] })),
        ]);
        if (signal?.aborted) return;
        setDetail(nextDetail);
        if (nextTrace) setTrace(nextTrace);
        setCheckpoints(nextCheckpoints.items ?? []);
      } catch (err) {
        if (signal?.aborted) return;
        setLoadError(errorMessage(err));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [runId],
  );

  useEffect(() => {
    lastSyncedKeyRef.current = '';
    const controller = new AbortController();
    void loadAll(controller.signal);
    return () => controller.abort();
  }, [loadAll]);

  // Refresh full detail & trace only when SSE reports a new seq or status.
  useEffect(() => {
    if (!runId || stream.state.lastSeq === 0) return;
    const key = `${runId}:${stream.state.lastSeq}:${stream.state.status}`;
    if (lastSyncedKeyRef.current === key) return;
    lastSyncedKeyRef.current = key;
    void loadAll();
  }, [loadAll, runId, stream.state.lastSeq, stream.state.status]);

  const handleCopy = async (label: string, value?: string | null) => {
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      void message.success(`已复制 ${label}`);
    } catch {
      void message.warning('浏览器限制，请手动复制');
    }
  };

  const handleCancel = async () => {
    if (!runId) return;
    setActionBusy('cancel');
    try {
      const res = await agentApi.cancelRun(runId);
      void message.info(res.message || `任务已更新为 ${runStatusLabel(res.status)}`);
      await Promise.all([stream.refresh(), loadAll()]);
    } catch (err) {
      void message.error(errorMessage(err));
    } finally {
      setActionBusy(null);
    }
  };

  const handleResume = async () => {
    if (!runId) return;
    setActionBusy('resume');
    try {
      const res = await agentApi.resumeRun(runId);
      void message.success(`已触发恢复：${runStatusLabel(res.status)}`);
      await Promise.all([stream.refresh(), loadAll()]);
    } catch (err) {
      void message.error(errorMessage(err));
    } finally {
      setActionBusy(null);
    }
  };

  const activeStatus =
    stream.state.status !== 'UNKNOWN' ? stream.state.status : (detail?.status ?? 'UNKNOWN');
  const activeProgress =
    stream.state.progress > 0 ? stream.state.progress : (detail?.progress ?? 0);
  const activeNode = stream.state.currentNode ?? detail?.current_node ?? null;
  const terminal = isTerminalStatus(activeStatus);
  const canResume =
    activeStatus === 'WAITING_EVENT' ||
    activeStatus === 'WAITING_APPROVAL' ||
    activeStatus === 'WAITING_CONFIRMATION' ||
    activeStatus === 'FAILED';

  const resultSummary = (detail?.result_summary ?? {}) as Record<string, unknown>;
  const routing = (resultSummary.routing ?? {}) as RoutingSummary;
  const childRuns = Array.isArray(resultSummary.children)
    ? (resultSummary.children as ChildRunRef[])
    : [];
  const finalResponse =
    asString(resultSummary.content) ??
    asString(resultSummary.final_response) ??
    asString(resultSummary.answer) ??
    asString(resultSummary.summary) ??
    asString(resultSummary.message);
  const softWarnings = [
    ...asStringList(resultSummary.warnings),
    ...asStringList(resultSummary.soft_warnings),
  ];
  const reviewNotes = asString(
    (resultSummary.review as Record<string, unknown> | undefined)?.summary,
  );
  const reviewWarnings = asStringList(
    (resultSummary.review as Record<string, unknown> | undefined)?.warnings,
  );
  const allWarnings = Array.from(new Set([...softWarnings, ...reviewWarnings]));

  const approvals: RunApprovalRef[] =
    trace?.approvals?.length
      ? trace.approvals
      : ((detail?.approvals as RunApprovalRef[] | undefined) ?? []);

  const totalInputTokens = trace?.totals?.input_tokens ?? detail?.token_input ?? 0;
  const totalOutputTokens = trace?.totals?.output_tokens ?? detail?.token_output ?? 0;
  const totalCost = trace?.totals?.cost_microcents ?? detail?.cost_microcents ?? 0;
  const totalLatency = trace?.totals?.latency_ms ?? null;

  const toolColumns: ColumnsType<RunToolCall> = [
    { title: '步骤', dataIndex: 'step_no', key: 'step_no', width: 64 },
    {
      title: '专家',
      dataIndex: 'agent_name',
      key: 'agent_name',
      width: 140,
      render: (value?: string | null) => value || '—',
    },
    {
      title: '工具名',
      dataIndex: 'tool_name',
      key: 'tool_name',
      render: (value?: string) => <Typography.Text code>{value || '—'}</Typography.Text>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 110,
      render: (value?: string) => (
        <Tag
          color={
            value === 'OK' || value === 'SUCCEEDED'
              ? 'success'
              : value === 'FAILED' || value === 'REJECTED'
                ? 'error'
                : value === 'WAITING_APPROVAL' || value === 'PENDING'
                  ? 'orange'
                  : 'default'
          }
        >
          {value || '—'}
        </Tag>
      ),
    },
    {
      title: '耗时',
      dataIndex: 'duration_ms',
      key: 'duration_ms',
      width: 100,
      render: (value?: number | null) => <span className="tabular-nums">{formatLatency(value)}</span>,
    },
    {
      title: '审批',
      dataIndex: 'approval_id',
      key: 'approval_id',
      width: 120,
      render: (approvalId?: string | null) =>
        approvalId ? (
          <Link to={`/ops/approvals/${encodeURIComponent(approvalId)}`}>前往审批</Link>
        ) : (
          '—'
        ),
    },
  ];

  const modelColumns: ColumnsType<RunModelCall> = [
    { title: '步骤', dataIndex: 'step_no', key: 'step_no', width: 64 },
    { title: '专家', dataIndex: 'agent_name', key: 'agent_name', width: 130, render: (v) => v || '—' },
    {
      title: '模型',
      key: 'model',
      render: (_, record) => `${record.provider ?? ''}${record.provider ? ' / ' : ''}${record.model ?? '—'}`,
    },
    { title: '用途', dataIndex: 'purpose', key: 'purpose', width: 130, render: (v) => v || '—' },
    {
      title: 'Token (入/出)',
      key: 'tokens',
      width: 130,
      render: (_, record) => (
        <span className="tabular-nums">
          {record.input_tokens ?? 0} / {record.output_tokens ?? 0}
        </span>
      ),
    },
    {
      title: '成本',
      dataIndex: 'cost_microcents',
      key: 'cost_microcents',
      width: 100,
      render: (value?: number) => <span className="tabular-nums">{formatMicrocents(value)}</span>,
    },
    {
      title: '耗时',
      dataIndex: 'latency_ms',
      key: 'latency_ms',
      width: 96,
      render: (value?: number) => <span className="tabular-nums">{formatLatency(value)}</span>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 90,
      render: (value?: string) => (
        <Tag color={value === 'OK' ? 'success' : value ? 'error' : 'default'}>{value || '—'}</Tag>
      ),
    },
  ];

  const checkpointColumns: ColumnsType<RunCheckpoint> = [
    { title: '版本', dataIndex: 'version', key: 'version', width: 72 },
    { title: '节点', dataIndex: 'node', key: 'node', render: (v) => <Typography.Text code>{v}</Typography.Text> },
    {
      title: '关联审批',
      dataIndex: 'approval_id',
      key: 'approval_id',
      render: (approvalId?: string | null) =>
        approvalId ? (
          <Link to={`/ops/approvals/${encodeURIComponent(approvalId)}`}>{approvalId}</Link>
        ) : (
          '—'
        ),
    },
    { title: '等待事件 ID', dataIndex: 'wait_id', key: 'wait_id', render: (v) => v || '—' },
    {
      title: '创建时间',
      dataIndex: 'created_at',
      key: 'created_at',
      width: 180,
      render: (value?: string | null) => formatDateTime(value),
    },
  ];

  const verificationColumns: ColumnsType<RunVerification> = [
    { title: '校验项', dataIndex: 'check_id', key: 'check_id', render: (v) => <Typography.Text code>{v}</Typography.Text> },
    {
      title: '结果',
      dataIndex: 'passed',
      key: 'passed',
      width: 90,
      render: (passed: boolean) => (
        <Tag color={passed ? 'success' : 'error'}>{passed ? '通过' : '未通过'}</Tag>
      ),
    },
    { title: '说明', dataIndex: 'message', key: 'message', render: (v) => v || '—' },
  ];

  return (
    <Space direction="vertical" size={18} style={{ width: '100%' }}>
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'flex-start',
          gap: 12,
          flexWrap: 'wrap',
        }}
      >
        <Space direction="vertical" size={6}>
          <Space size={8} wrap>
            <Link to="/ops/agent">
              <Button size="small" icon={<ArrowLeftOutlined />}>
                返回工作台
              </Button>
            </Link>
            <Tag color={runStatusColor(activeStatus)} style={{ margin: 0 }}>
              {runStatusLabel(activeStatus)}
            </Tag>
            <Tag style={{ margin: 0 }}>
              {terminal
                ? '已完成同步'
                : stream.mode === 'sse'
                  ? 'SSE 实时连接'
                  : stream.mode === 'polling'
                    ? '轮询兜底中'
                    : '待连接'}
            </Tag>
            {detail?.execution_mode ? (
              <Tag style={{ margin: 0 }}>{executionModeLabel(detail.execution_mode)}</Tag>
            ) : null}
          </Space>
          <Typography.Title level={4} style={{ margin: 0 }}>
            {detail?.goal || '正在加载任务详情…'}
          </Typography.Title>
          <Space size={16} wrap>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              Run ID: {runId}
              <Button
                type="text"
                size="small"
                icon={<CopyOutlined />}
                onClick={() => void handleCopy('Run ID', runId)}
              />
            </Typography.Text>
            {detail?.trace_id ? (
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                Trace ID: {detail.trace_id}
                <Button
                  type="text"
                  size="small"
                  icon={<CopyOutlined />}
                  onClick={() => void handleCopy('Trace ID', detail.trace_id)}
                />
              </Typography.Text>
            ) : null}
          </Space>
        </Space>
        <Space wrap>
          <Button
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void Promise.all([stream.refresh(), loadAll()])}
          >
            刷新
          </Button>
          {canResume ? (
            <Button
              icon={<PlayCircleOutlined />}
              loading={actionBusy === 'resume'}
              onClick={() => void handleResume()}
            >
              尝试恢复
            </Button>
          ) : null}
          {!terminal ? (
            <Popconfirm
              title="确认取消该任务？"
              description="已执行的写操作无法回滚；未执行的审批将尝试取消。"
              okText="确认取消"
              cancelText="保留"
              onConfirm={() => void handleCancel()}
            >
              <Button danger icon={<StopOutlined />} loading={actionBusy === 'cancel'}>
                取消任务
              </Button>
            </Popconfirm>
          ) : null}
        </Space>
      </div>

      {loadError ? <Alert type="error" showIcon message={loadError} /> : null}

      {activeStatus === 'MANUAL' ? (
        <Alert
          type="warning"
          showIcon
          icon={<WarningOutlined />}
          message="任务需要人工接管（未自动完成）"
          description={detail?.terminal_reason || detail?.error_message || '请检查下方校验结果、失败原因或审批单状态。'}
        />
      ) : null}
      {activeStatus === 'FAILED' ? (
        <Alert
          type="error"
          showIcon
          message={`任务执行失败${detail?.error_code ? `（${detail.error_code}）` : ''}`}
          description={detail?.error_message || detail?.terminal_reason || '请查看下方工具/模型调用与失败列表。'}
        />
      ) : null}
      {activeStatus === 'CANCELLED' ? (
        <Alert
          type="info"
          showIcon
          message="任务已取消"
          description={detail?.terminal_reason || '已执行的动作不会被自动回滚。'}
        />
      ) : null}
      {(activeStatus === 'WAITING_APPROVAL' || activeStatus === 'WAITING_CONFIRMATION') &&
      approvals.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          message={activeStatus === 'WAITING_CONFIRMATION' ? '等待人工确认后继续' : '等待审批通过后继续'}
          description={
            <Space wrap>
              <span>此任务已暂停在检查点，审批/确认完成后将自动恢复执行。</span>
              {approvals.map((ref) => (
                <Link key={ref.approval_id} to={`/ops/approvals/${encodeURIComponent(ref.approval_id)}`}>
                  <Button type="primary" size="small">
                    处理审批 {ref.tool_name ? `(${ref.tool_name})` : ''}
                  </Button>
                </Link>
              ))}
            </Space>
          }
        />
      ) : null}

      <Row gutter={[16, 16]}>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic
              title="执行进度"
              value={activeProgress}
              suffix="%"
              valueStyle={{ fontVariantNumeric: 'tabular-nums' }}
            />
            <Progress
              percent={activeProgress}
              showInfo={false}
              size="small"
              strokeColor={activeStatus === 'FAILED' ? undefined : '#0a0a0a'}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              节点：{activeNode || '—'}
            </Typography.Text>
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic
              title="Token 用量（入 / 出）"
              value={`${totalInputTokens} / ${totalOutputTokens}`}
              valueStyle={{ fontSize: 20, fontVariantNumeric: 'tabular-nums' }}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              模型：{detail?.model || '—'}
            </Typography.Text>
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic
              title="累计成本"
              value={formatMicrocents(totalCost)}
              valueStyle={{ fontSize: 20, fontVariantNumeric: 'tabular-nums' }}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              实际模型调用结算
            </Typography.Text>
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic
              title="累计耗时"
              value={formatLatency(totalLatency)}
              valueStyle={{ fontSize: 20, fontVariantNumeric: 'tabular-nums' }}
            />
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              完成：{formatDateTime(detail?.finished_at)}
            </Typography.Text>
          </Card>
        </Col>
      </Row>

      {(routing.routing_reason || (routing.domains && routing.domains.length > 0)) ? (
        <Card size="small" title="路由决策">
          <Descriptions size="small" column={{ xs: 1, md: 3 }}>
            <Descriptions.Item label="执行模式">
              {executionModeLabel(routing.execution_mode ?? detail?.execution_mode)}
            </Descriptions.Item>
            <Descriptions.Item label="路由方式">
              {routing.method || '—'}
              {typeof routing.confidence === 'number' ? `（置信度 ${(routing.confidence * 100).toFixed(0)}%）` : ''}
            </Descriptions.Item>
            <Descriptions.Item label="涉及领域">
              {routing.domains?.length
                ? routing.domains.map((domain) => <Tag key={domain}>{domain}</Tag>)
                : '—'}
            </Descriptions.Item>
            <Descriptions.Item label="路由依据" span={3}>
              {routing.routing_reason || '—'}
            </Descriptions.Item>
          </Descriptions>
        </Card>
      ) : null}

      {allWarnings.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          message="审核软警告（保留供人工参考，不等于阻断）"
          description={
            <ul style={{ margin: '4px 0 0', paddingInlineStart: 18 }}>
              {allWarnings.map((warning) => (
                <li key={warning}>{warning}</li>
              ))}
            </ul>
          }
        />
      ) : null}

      {finalResponse || reviewNotes ? (
        <Card
          size="small"
          title={
            <Space size={6}>
              <CheckCircleOutlined />
              <span>执行结论 / 汇总</span>
            </Space>
          }
        >
          {finalResponse ? (
            <div style={{ marginBottom: reviewNotes ? 12 : 0 }}>
              <AgentMarkdown content={finalResponse} />
            </div>
          ) : null}
          {reviewNotes ? (
            <Typography.Text type="secondary">审核意见：{reviewNotes}</Typography.Text>
          ) : null}
        </Card>
      ) : null}

      {childRuns.length > 0 ? (
        <Card size="small" title={`子专家协作任务（${childRuns.length}）`}>
          <Space wrap size={10}>
            {childRuns.map((child) => (
              <Link
                key={child.run_id}
                to={`/ops/agent/runs/${encodeURIComponent(child.run_id)}`}
              >
                <Button size="small">
                  <Space size={6}>
                    <span>{child.agent_name || child.run_id.slice(0, 8)}</span>
                    <Tag color={runStatusColor(child.status)} style={{ margin: 0 }}>
                      {runStatusLabel(child.status)}
                    </Tag>
                  </Space>
                </Button>
              </Link>
            ))}
          </Space>
        </Card>
      ) : null}

      <Card size="small">
        <Tabs
          items={[
            {
              key: 'tools',
              label: `工具调用 (${trace?.tool_calls?.length ?? 0})`,
              children: (
                <Table<RunToolCall>
                  rowKey={(record) => record.call_id || `${record.step_no}-${record.tool_name}-${record.created_at ?? ''}`}
                  size="small"
                  columns={toolColumns}
                  dataSource={trace?.tool_calls ?? []}
                  pagination={false}
                  expandable={{
                    expandedRowRender: (record) => (
                      <Row gutter={12}>
                        <Col xs={24} md={12}>
                          <Typography.Text strong style={{ fontSize: 12 }}>入参（脱敏）</Typography.Text>
                          <pre style={{ fontSize: 11, background: '#fafafa', padding: 10, borderRadius: 6, overflowX: 'auto' }}>
                            {formatJson(record.args_json_redacted)}
                          </pre>
                        </Col>
                        <Col xs={24} md={12}>
                          <Typography.Text strong style={{ fontSize: 12 }}>出参（脱敏）</Typography.Text>
                          <pre style={{ fontSize: 11, background: '#fafafa', padding: 10, borderRadius: 6, overflowX: 'auto' }}>
                            {formatJson(record.result_json_redacted)}
                          </pre>
                        </Col>
                      </Row>
                    ),
                  }}
                  locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无工具调用记录" /> }}
                />
              ),
            },
            {
              key: 'models',
              label: `模型调用 (${trace?.model_calls?.length ?? 0})`,
              children: (
                <Table<RunModelCall>
                  rowKey={(record) => `${record.step_no}-${record.purpose ?? ''}-${record.created_at ?? ''}`}
                  size="small"
                  columns={modelColumns}
                  dataSource={trace?.model_calls ?? []}
                  pagination={false}
                  locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无模型调用记录" /> }}
                />
              ),
            },
            {
              key: 'checkpoints',
              label: `检查点 (${checkpoints.length})`,
              children: (
                <Table<RunCheckpoint>
                  rowKey={(record) => String(record.version)}
                  size="small"
                  columns={checkpointColumns}
                  dataSource={checkpoints}
                  pagination={false}
                  locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无检查点" /> }}
                />
              ),
            },
            {
              key: 'checks',
              label: `校验与审批 (${(trace?.verifications?.length ?? 0) + approvals.length})`,
              children: (
                <Space direction="vertical" size={16} style={{ width: '100%' }}>
                  {trace?.failures && trace.failures.length > 0 ? (
                    <Alert
                      type="error"
                      showIcon
                      message="硬阻断 / 失败记录"
                      description={trace.failures.map((failure) => (
                        <div key={`${failure.stage}-${failure.error_code}`}>
                          [{failure.stage || 'run'}] {failure.error_code}: {failure.message}
                        </div>
                      ))}
                    />
                  ) : null}
                  {approvals.length > 0 ? (
                    <div>
                      <Typography.Text strong>关联审批 / 确认</Typography.Text>
                      <div style={{ marginTop: 8, display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                        {approvals.map((ref) => (
                          <Link key={ref.approval_id} to={`/ops/approvals/${encodeURIComponent(ref.approval_id)}`}>
                            <Button size="small">
                              {ref.tool_name || '审批单'} · {ref.status || '查看'}
                            </Button>
                          </Link>
                        ))}
                      </div>
                    </div>
                  ) : null}
                  <Table<RunVerification>
                    rowKey="check_id"
                    size="small"
                    columns={verificationColumns}
                    dataSource={trace?.verifications ?? []}
                    pagination={false}
                    locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无校验结果" /> }}
                  />
                </Space>
              ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}
