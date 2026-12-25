import { useCallback, useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { approvalsApi } from '@/api/approvals';
import { errorMessage, isApiError } from '@/api/errors';
import type { ApprovalDecisionResponse, ApprovalEvent, ApprovalRequest } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { ApprovalActionButtons } from '@/components/approvals/ApprovalActionButtons';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  approvalBizTypeLabel,
  approvalEventLabel,
  approvalModeLabel,
  approvalRiskColor,
  approvalRiskLabel,
  approvalStatusColor,
  approvalStatusLabel,
  displayUserName,
  formatApprovalTime,
  formatSanitizedJson,
  sanitizeApprovalText,
} from './approvalUtils';
import {
  ApprovalDecisionModal,
  type ApprovalDecisionAction,
} from './components/ApprovalDecisionModal';
import { useApprovalResource } from './useApprovalResource';

const CONFLICT_ERROR_CODES = new Set([
  'STATE_CONFLICT',
  'APPROVAL_CONSUMED',
  'APPROVAL_PARAMS_CHANGED',
  'APPROVAL_EXPIRED',
  'SELF_APPROVAL_FORBIDDEN',
]);

async function loadAllApprovalEvents(
  approvalId: string,
  signal: AbortSignal,
): Promise<{ items: ApprovalEvent[]; total: number }> {
  const items: ApprovalEvent[] = [];
  let page = 1;
  let total = 0;
  for (let guard = 0; guard < 100; guard += 1) {
    const response = await approvalsApi.listApprovalEvents(
      approvalId,
      { page, page_size: 100 },
      { signal },
    );
    const pageItems = response.items ?? [];
    total = response.total ?? items.length + pageItems.length;
    items.push(...pageItems);
    if (items.length >= total || pageItems.length === 0 || signal.aborted) break;
    page += 1;
  }
  const sorted = [...items].sort((a, b) => {
    const timeCompare = (a.created_at ?? '').localeCompare(b.created_at ?? '');
    return timeCompare !== 0 ? timeCompare : a.id.localeCompare(b.id);
  });
  return { items: sorted, total };
}

function JsonBlock({ value, testId }: { value: unknown; testId: string }) {
  const text = formatSanitizedJson(value);
  if (!text) return <Typography.Text type="secondary">无</Typography.Text>;
  return (
    <pre
      data-testid={testId}
      style={{
        margin: 0,
        padding: 12,
        background: '#fafafa',
        borderRadius: 6,
        whiteSpace: 'pre-wrap',
        wordBreak: 'break-word',
        maxHeight: 360,
        overflow: 'auto',
      }}
    >
      {text}
    </pre>
  );
}

export function ApprovalDetailPage() {
  const { id } = useParams<{ id: string }>();
  const currentUser = useAuthStore((state) => state.user);
  const [decisionAction, setDecisionAction] = useState<ApprovalDecisionAction | null>(null);
  const [decisionNotice, setDecisionNotice] = useState<string | null>(null);

  const approvalResource = useApprovalResource<ApprovalRequest>(
    id ? `approval:${id}` : '',
    (signal) => approvalsApi.getApproval(id as string, { signal }),
  );
  const eventsResource = useApprovalResource(
    id ? `approval-events:${id}` : '',
    (signal) => loadAllApprovalEvents(id as string, signal),
  );
  usePageTitle('审批详情 - ShopOps 运营端', '查看审批/确认单详情、证据、执行结果与事件时间线。');

  const refreshAfterDecision = useCallback(() => {
    approvalResource.retry();
    eventsResource.retry();
  }, [approvalResource, eventsResource]);

  if (approvalResource.loading && !approvalResource.data) {
    return <StateView kind="loading" description="正在加载审批详情…" />;
  }

  if (approvalResource.error && !approvalResource.data) {
    const error = approvalResource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该审批"
          description="当前账号没有访问该店铺审批的权限，或审批属于其他店铺。"
        />
      );
    }
    if (isApiError(error) && (error.code === 'NOT_FOUND' || error.httpStatus === 404)) {
      return (
        <StateView
          kind="not-found"
          title="审批不存在"
          description="审批不存在或对当前账号不可见。"
          action={
            <Link to="/ops/approvals">
              <Button type="primary">返回审批列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="审批详情加载失败"
        description={errorMessage(error)}
        error={error instanceof Error ? error : null}
        onRetry={approvalResource.retry}
      />
    );
  }

  const approval = approvalResource.data;
  if (!approval) {
    return (
      <StateView
        kind="not-found"
        title="审批不存在"
        description="未找到可展示的审批记录。"
        action={
          <Link to="/ops/approvals">
            <Button type="primary">返回审批列表</Button>
          </Link>
        }
      />
    );
  }

  const events = eventsResource.data?.items ?? [];
  const handleDecisionSuccess = async (result: ApprovalDecisionResponse) => {
    setDecisionAction(null);
    setDecisionNotice(
      `操作已提交，已刷新审批详情与事件；响应状态：${approvalStatusLabel(result.status)}，最终以后端详情为准。`,
    );
    refreshAfterDecision();
  };

  const handleDecisionError = (caught: unknown) => {
    if (isApiError(caught) && CONFLICT_ERROR_CODES.has(caught.code)) {
      refreshAfterDecision();
    }
  };

  const requesterDisplay = displayUserName(
    approval.requester_name,
    approval.requester_user_id,
    currentUser?.id,
  );
  const deciderDisplay = approval.decided_by
    ? displayUserName(approval.decided_by_name, approval.decided_by, currentUser?.id)
    : '—';

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="approval-detail">
      <Link to="/ops/approvals">返回审批列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>审批详情</Typography.Title>
          <Space wrap>
            <Tag color={approval.approval_mode === 'APPROVAL' ? 'red' : 'blue'}>
              {approvalModeLabel(approval.approval_mode)}
            </Tag>
            <Tag color={approvalStatusColor(approval.status)} data-testid="approval-detail-status">
              {approvalStatusLabel(approval.status)}
            </Tag>
            <Tag color={approvalRiskColor(approval.risk_level)}>
              {approvalRiskLabel(approval.risk_level)}
            </Tag>
            <Typography.Text strong>{approval.action_type}</Typography.Text>
          </Space>
          <Typography.Paragraph style={{ marginTop: 8, marginBottom: 0 }}>
            {approval.summary || '无摘要'}
          </Typography.Paragraph>
        </div>
        <ApprovalActionButtons
          mode={approval.approval_mode}
          status={approval.status}
          requesterUserId={approval.requester_user_id}
          onApprove={() => setDecisionAction('approve')}
          onConfirm={() => setDecisionAction('confirm')}
          onReject={() => setDecisionAction('reject')}
          onRequestRevision={() => setDecisionAction('request-revision')}
          onCancel={() => setDecisionAction('cancel')}
        />
      </div>

      {decisionNotice ? (
        <Alert
          type="info"
          showIcon
          message={decisionNotice}
          data-testid="approval-decision-notice"
        />
      ) : null}

      {approval.status === 'EXECUTION_FAILED' ? (
        <Alert
          type="error"
          showIcon
          data-testid="approval-execution-failed"
          message="审批执行失败"
          description={`${approval.execution_error_type ?? '执行失败'}：${sanitizeApprovalText(
            approval.execution_error_message ?? '未返回失败原因',
          )}`}
        />
      ) : null}

      <Card title="基本信息" size="small">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Typography.Text>审批 ID：{approval.id}</Typography.Text>
          <Typography.Text>申请人：{requesterDisplay}</Typography.Text>
          {approval.biz_type ? (
            <Typography.Text>
              业务对象：{approvalBizTypeLabel(approval.biz_type)}
              {approval.biz_id ? ` / ${approval.biz_id}` : ''}
            </Typography.Text>
          ) : null}
          {approval.expected_biz_version != null ? (
            <Typography.Text>期望业务版本：{approval.expected_biz_version}</Typography.Text>
          ) : null}
          {approval.params_hash ? (
            <Typography.Text>参数哈希：{approval.params_hash}</Typography.Text>
          ) : null}
          <Typography.Text>创建时间：{formatApprovalTime(approval.created_at)}</Typography.Text>
          <Typography.Text>过期时间：{formatApprovalTime(approval.expires_at)}</Typography.Text>
          {approval.agent_run_id ? (
            <Typography.Text>
              Agent Run：
              <Link to={`/ops/agent/runs/${approval.agent_run_id}`}>{approval.agent_run_id}</Link>
            </Typography.Text>
          ) : null}
          {approval.checkpoint_id ? (
            <Typography.Text>Checkpoint：{approval.checkpoint_id}</Typography.Text>
          ) : null}
          {approval.decided_by ? (
            <Typography.Text>
              决策人：{deciderDisplay}（{formatApprovalTime(approval.decided_at)}）
            </Typography.Text>
          ) : null}
          {approval.decision_comment ? (
            <Typography.Text>
              决策备注：{sanitizeApprovalText(approval.decision_comment)}
            </Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="关键参数（只读）" size="small">
        <Typography.Paragraph type="secondary">
          审批参数不可在此页面修改；敏感字段已脱敏展示。
        </Typography.Paragraph>
        <JsonBlock value={approval.params_json} testId="approval-params" />
      </Card>

      <Card title="证据" size="small">
        <JsonBlock value={approval.evidence_json} testId="approval-evidence" />
      </Card>

      <Card title="执行结果" size="small" data-testid="approval-execution">
        <Space direction="vertical" size="small" style={{ width: '100%' }}>
          <Typography.Text>执行次数：{approval.execution_attempts ?? 0}</Typography.Text>
          <Typography.Text>执行时间：{formatApprovalTime(approval.executed_at)}</Typography.Text>
          <Typography.Text>消费时间：{formatApprovalTime(approval.consumed_at)}</Typography.Text>
          {approval.execution_error_type ? (
            <Alert
              type="error"
              showIcon
              message={`执行错误：${approval.execution_error_type}`}
              description={sanitizeApprovalText(approval.execution_error_message ?? '')}
            />
          ) : null}
          <JsonBlock value={approval.execution_result_json} testId="approval-execution-result" />
        </Space>
      </Card>

      <Card title="事件时间线" size="small" data-testid="approval-timeline">
        {eventsResource.loading && !eventsResource.data ? (
          <StateView kind="loading" description="正在加载事件时间线…" />
        ) : eventsResource.error && !eventsResource.data ? (
          <Alert
            type="error"
            showIcon
            message="事件时间线加载失败"
            description={errorMessage(eventsResource.error)}
            action={
              <Button size="small" onClick={eventsResource.retry}>
                重试
              </Button>
            }
          />
        ) : events.length === 0 ? (
          <StateView kind="empty" title="暂无审批事件" description="当前审批还没有事件记录。" />
        ) : (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            {events.map((event) => (
              <div key={event.id} data-testid={`approval-event-${event.id}`}>
                <Space wrap>
                  <Tag color="blue">{approvalEventLabel(event.event_type)}</Tag>
                  <Typography.Text strong>
                    {displayUserName(event.actor_name, event.actor_id, currentUser?.id)}
                  </Typography.Text>
                  <Typography.Text type="secondary">
                    {formatApprovalTime(event.created_at)}
                  </Typography.Text>
                </Space>
                {event.comment ? (
                  <Typography.Paragraph style={{ marginTop: 4, marginBottom: 0 }}>
                    {sanitizeApprovalText(event.comment)}
                  </Typography.Paragraph>
                ) : null}
              </div>
            ))}
          </Space>
        )}
      </Card>

      {decisionAction ? (
        <ApprovalDecisionModal
          approvalId={approval.id}
          action={decisionAction}
          onClose={() => setDecisionAction(null)}
          onSuccess={handleDecisionSuccess}
          onError={handleDecisionError}
        />
      ) : null}
    </Space>
  );
}
