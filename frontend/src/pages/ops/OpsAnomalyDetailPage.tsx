import { useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link, useParams } from 'react-router-dom';
import { errorMessage, isApiError } from '@/api/errors';
import {
  opsAnomaliesApi,
  type AnomalyDirectActionType,
} from '@/api/anomalies';
import type { AnomalyTicket } from '@/api/types';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatDateTime } from '@/pages/consumer/consumerUtils';
import { useConsumerResource } from '@/pages/consumer/useConsumerResource';
import { formatSanitizedJson } from './approvalUtils';
import { severityColor, severityLabel } from './opsProductUtils';
import {
  anomalyActionStatusColor,
  anomalyActionStatusLabel,
  anomalyActionTypeLabel,
  anomalyPriorityColor,
  anomalyPriorityLabel,
  anomalyTicketStatusColor,
  anomalyTicketStatusLabel,
  anomalyTypeLabel,
  canAckAnomaly,
  canAckAnomalyStatus,
  canCloseAnomaly,
  canExecuteAnomalyActions,
  canModifyAnomalyStatus,
  canProposeAnomalyAction,
  canSaveAnomalyPlan,
  canTakeoverAnomaly,
} from './anomalyUtils';
import { AnomalyActionModal, type AnomalyActionOutcome } from './components/AnomalyActionModal';
import { AnomalyPlanModal } from './components/AnomalyPlanModal';
import { AnomalyReasonModal } from './components/AnomalyReasonModal';

const DIRECT_ACTIONS: AnomalyDirectActionType[] = [
  'EXPEDITE_WAREHOUSE',
  'CONTACT_CUSTOMER',
  'MARK_ORDER_RISK',
];

export function OpsAnomalyDetailPage() {
  const { id } = useParams<{ id: string }>();
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);

  const [reasonModal, setReasonModal] = useState<'manual-takeover' | 'close' | null>(null);
  const [planOpen, setPlanOpen] = useState(false);
  const [directActionType, setDirectActionType] = useState<AnomalyDirectActionType | null>(null);
  const [proposalOpen, setProposalOpen] = useState(false);
  const [notice, setNotice] = useState<{ text: string; approvalId?: string } | null>(null);

  const resource = useConsumerResource<AnomalyTicket>(
    id && !platformAdmin ? `ops-anomaly:${id}:${selectedStoreId ?? ''}` : '',
    (signal) => opsAnomaliesApi.get(id as string, { signal }),
  );
  usePageTitle('异常详情 - ShopOps 运营端', '查看异常证据/计划/动作并执行确认动作或审批提案。');

  const ackAction = useIdempotentAction<AnomalyTicket>(`ops:anomaly:ack:${id ?? ''}`, (key) => {
    if (!id) throw new Error('missing anomaly ticket id');
    return opsAnomaliesApi.ack(id, key);
  });

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入异常管理"
        description="订单异常属于店铺业务页面，平台管理员不能进入店铺异常操作。"
      />
    );
  }

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载异常工单详情…" />;
  }

  if (resource.error && !resource.data) {
    const error = resource.error;
    if (isApiError(error) && error.httpStatus === 403) {
      return (
        <StateView
          kind="forbidden"
          title="无权查看该异常工单"
          description="当前账号没有查看该店铺异常工单的权限。"
        />
      );
    }
    if (isApiError(error) && (error.httpStatus === 404 || error.code === 'NOT_FOUND')) {
      return (
        <StateView
          kind="not-found"
          title="异常工单不存在"
          description="异常工单不存在或对当前账号不可见。"
          action={
            <Link to="/ops/anomalies">
              <Button type="primary">返回异常列表</Button>
            </Link>
          }
        />
      );
    }
    return (
      <StateView
        kind="error"
        title="异常工单详情加载失败"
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
        title="异常工单不存在"
        description="未找到可展示的异常工单。"
        action={
          <Link to="/ops/anomalies">
            <Button type="primary">返回异常列表</Button>
          </Link>
        }
      />
    );
  }

  const roleCanAck = canAckAnomaly(storeRole, user?.platform_role);
  const roleCanPlan = canSaveAnomalyPlan(storeRole, user?.platform_role);
  const roleCanTakeover = canTakeoverAnomaly(storeRole, user?.platform_role);
  const roleCanClose = canCloseAnomaly(storeRole, user?.platform_role);
  const roleCanActions = canExecuteAnomalyActions(storeRole, user?.platform_role);
  const roleCanPropose = canProposeAnomalyAction(storeRole, user?.platform_role);
  const hasAnyWrite =
    roleCanAck || roleCanPlan || roleCanTakeover || roleCanClose || roleCanActions || roleCanPropose;

  const modifiable = canModifyAnomalyStatus(ticket.status);
  const showAck = roleCanAck && canAckAnomalyStatus(ticket.status);
  const showPlan = roleCanPlan && modifiable;
  const showTakeover = roleCanTakeover && modifiable;
  const showClose = roleCanClose && modifiable;
  const showActions = roleCanActions && modifiable;
  const showProposal = roleCanPropose && modifiable;

  const runAck = async () => {
    if (ackAction.pending) return;
    const result = await ackAction.run();
    if (result) {
      setNotice({ text: '异常已接单（OPEN→ANALYZING），已刷新异常工单。' });
      resource.retry();
    }
  };

  const handleActionOutcome = (outcome: AnomalyActionOutcome) => {
    setDirectActionType(null);
    setProposalOpen(false);
    if (outcome.mode === 'direct') {
      setNotice({
        text: `已执行异常动作 ${anomalyActionTypeLabel(outcome.action.action_type)}，已刷新异常工单。`,
      });
    } else {
      setNotice({
        text: '已创建异常动作确认提案，已刷新异常工单；请前往审批中心确认。',
        approvalId: outcome.proposal.approval_id,
      });
    }
    resource.retry();
  };

  const actions = ticket.actions ?? [];

  return (
    <Space
      direction="vertical"
      size="middle"
      style={{ width: '100%' }}
      data-testid="ops-anomaly-detail"
    >
      <Link to="/ops/anomalies">返回异常列表</Link>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>异常详情</Typography.Title>
          <Space wrap>
            <Typography.Text strong>异常单号：{ticket.id}</Typography.Text>
            <Tag
              color={anomalyTicketStatusColor(ticket.status)}
              data-testid="anomaly-detail-status"
            >
              {anomalyTicketStatusLabel(ticket.status)}
            </Tag>
            <Tag>{anomalyTypeLabel(ticket.anomaly_type)}</Tag>
            <Tag color={severityColor(ticket.risk_level)}>
              风险：{severityLabel(ticket.risk_level)} / {ticket.risk_level}
            </Tag>
            <Tag color={anomalyPriorityColor(ticket.priority)}>
              {anomalyPriorityLabel(ticket.priority)}
            </Tag>
            {!hasAnyWrite ? <Tag>只读</Tag> : null}
          </Space>
        </div>
        <Space wrap>
          {showAck ? (
            <Button
              type="primary"
              loading={ackAction.pending}
              disabled={ackAction.pending}
              data-testid="anomaly-ack-button"
              onClick={() => void runAck()}
            >
              确认/接单
            </Button>
          ) : null}
          {showPlan ? (
            <Button data-testid="open-anomaly-plan" onClick={() => setPlanOpen(true)}>
              编辑异常计划
            </Button>
          ) : null}
          {showTakeover ? (
            <Button
              data-testid="open-manual-takeover"
              onClick={() => setReasonModal('manual-takeover')}
            >
              转人工
            </Button>
          ) : null}
          {showClose ? (
            <Button
              danger
              data-testid="open-anomaly-close"
              onClick={() => setReasonModal('close')}
            >
              关闭异常
            </Button>
          ) : null}
        </Space>
      </div>

      {notice ? (
        <Alert
          type="success"
          showIcon
          message={notice.text}
          description={
            notice.approvalId ? (
              <Link
                to={`/ops/approvals/${notice.approvalId}`}
                data-testid="anomaly-proposal-approval-link"
              >
                前往审批中心查看（{notice.approvalId}）
              </Link>
            ) : undefined
          }
          data-testid="anomaly-detail-notice"
        />
      ) : null}
      {ackAction.error ? (
        <Alert
          type="error"
          showIcon
          message="确认/接单失败"
          description={errorMessage(ackAction.error)}
          data-testid="anomaly-ack-error"
        />
      ) : null}

      <Card title="人工异常动作（直接视为确认）" size="small" data-testid="anomaly-direct-actions">
        {showActions ? (
          <Space wrap>
            {DIRECT_ACTIONS.map((actionType) => (
              <Button
                key={actionType}
                data-testid={`anomaly-action-${actionType}`}
                onClick={() => setDirectActionType(actionType)}
              >
                {anomalyActionTypeLabel(actionType)}（{actionType}）
              </Button>
            ))}
          </Space>
        ) : (
          <Typography.Text type="secondary" data-testid="anomaly-direct-actions-readonly">
            {canModifyAnomalyStatus(ticket.status)
              ? '当前角色不可直接执行异常动作（仅 STORE_ADMIN/OPS/CS）。'
              : '异常工单已关闭，不可再执行动作。'}
          </Typography.Text>
        )}
        {showProposal ? (
          <Space direction="vertical" size="small" style={{ width: '100%', marginTop: 8 }}>
            <Typography.Text type="secondary">
              Agent 提案入口：调用 POST /api/ops/actions 创建 CONFIRMATION 动作提案，不直接执行，提交后前往审批中心。
            </Typography.Text>
            <Button data-testid="open-anomaly-proposal" onClick={() => setProposalOpen(true)}>
              提交动作提案（审批中心）
            </Button>
          </Space>
        ) : null}
      </Card>

      <Card title="基本信息" size="small">
        <Space direction="vertical" size="small">
          <Space wrap size="middle">
            <Typography.Text>异常类型：{anomalyTypeLabel(ticket.anomaly_type)}</Typography.Text>
            <Typography.Text>
              范围：{ticket.scope_type} / {ticket.scope_id}
            </Typography.Text>
            {ticket.order_id ? (
              <Typography.Text>
                关联订单：
                <Link to={`/ops/orders/${ticket.order_id}`} data-testid="anomaly-order-link">
                  {ticket.order_id}
                </Link>
              </Typography.Text>
            ) : (
              <Typography.Text type="secondary">未关联订单</Typography.Text>
            )}
            {ticket.version != null ? (
              <Typography.Text type="secondary">版本：v{ticket.version}</Typography.Text>
            ) : null}
          </Space>
          <Space wrap size="middle">
            <Typography.Text type="secondary">
              首次发现：{formatDateTime(ticket.first_detected_at)}
            </Typography.Text>
            <Typography.Text type="secondary">
              最近发现：{formatDateTime(ticket.last_detected_at)}
            </Typography.Text>
            {ticket.closed_at ? (
              <Typography.Text type="secondary">
                关闭时间：{formatDateTime(ticket.closed_at)}
              </Typography.Text>
            ) : null}
          </Space>
          {ticket.close_reason ? (
            <Typography.Text>关闭原因：{ticket.close_reason}</Typography.Text>
          ) : null}
        </Space>
      </Card>

      <Card title="证据" size="small" data-testid="anomaly-evidence-card">
        {ticket.evidence_json ? (
          <pre
            data-testid="anomaly-evidence-json"
            style={{
              margin: 0,
              padding: 8,
              background: '#fafafa',
              borderRadius: 6,
              whiteSpace: 'pre-wrap',
              wordBreak: 'break-word',
              maxHeight: 280,
              overflow: 'auto',
            }}
          >
            {formatSanitizedJson(ticket.evidence_json)}
          </pre>
        ) : (
          <Typography.Text type="secondary">暂无证据。</Typography.Text>
        )}
      </Card>

      <Card title="异常计划（仅保存不执行）" size="small" data-testid="anomaly-plan-card">
        {ticket.plan_json ? (
          <pre
            data-testid="anomaly-plan-json"
            style={{
              margin: 0,
              padding: 8,
              background: '#fafafa',
              borderRadius: 6,
              whiteSpace: 'pre-wrap',
              wordBreak: 'break-word',
              maxHeight: 240,
              overflow: 'auto',
            }}
          >
            {formatSanitizedJson(ticket.plan_json)}
          </pre>
        ) : (
          <Typography.Text type="secondary">尚未保存异常计划。</Typography.Text>
        )}
      </Card>

      <Card title="动作记录" size="small" data-testid="anomaly-actions-card">
        {actions.length === 0 ? (
          <Typography.Text type="secondary">暂无异常动作记录。</Typography.Text>
        ) : (
          <Space direction="vertical" size="small" style={{ width: '100%' }}>
            {actions.map((action) => (
              <div
                key={action.id}
                data-testid={`anomaly-action-record-${action.id}`}
                style={{ padding: 8, border: '1px solid #f0f0f0', borderRadius: 6 }}
              >
                <Space direction="vertical" size={4} style={{ width: '100%' }}>
                  <Space wrap>
                    <Tag color={anomalyActionStatusColor(action.status)}>
                      {anomalyActionStatusLabel(action.status)}
                    </Tag>
                    <Tag>{anomalyActionTypeLabel(action.action_type)}</Tag>
                    {action.executed_at ? (
                      <Typography.Text type="secondary">
                        执行时间：{formatDateTime(action.executed_at)}
                      </Typography.Text>
                    ) : null}
                    {action.approval_id ? (
                      <Link
                        to={`/ops/approvals/${action.approval_id}`}
                        data-testid={`anomaly-action-approval-${action.id}`}
                      >
                        查看审批
                      </Link>
                    ) : null}
                  </Space>
                  {action.params_json ? (
                    <pre
                      data-testid={`anomaly-action-params-${action.id}`}
                      style={{
                        margin: 0,
                        padding: 6,
                        background: '#fafafa',
                        borderRadius: 4,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 120,
                        overflow: 'auto',
                      }}
                    >
                      {formatSanitizedJson(action.params_json)}
                    </pre>
                  ) : null}
                  {action.result_json ? (
                    <pre
                      data-testid={`anomaly-action-result-${action.id}`}
                      style={{
                        margin: 0,
                        padding: 6,
                        background: '#fafafa',
                        borderRadius: 4,
                        whiteSpace: 'pre-wrap',
                        wordBreak: 'break-word',
                        maxHeight: 120,
                        overflow: 'auto',
                      }}
                    >
                      {formatSanitizedJson(action.result_json)}
                    </pre>
                  ) : null}
                </Space>
              </div>
            ))}
          </Space>
        )}
      </Card>

      {reasonModal === 'manual-takeover' ? (
        <AnomalyReasonModal
          scopeKey={`ops:anomaly:manual-takeover:${ticket.id}`}
          title="转人工处理"
          description="非 CLOSED 异常工单可转人工；工单状态变为 MANUAL，写审计并保留上下文与已执行动作。"
          submitLabel="确认转人工"
          onSubmit={(reason, key) =>
            opsAnomaliesApi.manualTakeover(ticket.id, { reason }, key)
          }
          onClose={() => setReasonModal(null)}
          onSuccess={() => {
            setReasonModal(null);
            setNotice({ text: '已转人工处理（MANUAL），已刷新异常工单。' });
            resource.retry();
          }}
        />
      ) : null}

      {reasonModal === 'close' ? (
        <AnomalyReasonModal
          scopeKey={`ops:anomaly:close:${ticket.id}`}
          title="关闭异常"
          description="关闭必须填写原因；关闭后状态置为 CLOSED 并释放 active_key，CLOSED 幂等返回。"
          submitLabel="确认关闭"
          onSubmit={(reason, key) => opsAnomaliesApi.close(ticket.id, { reason }, key)}
          onClose={() => setReasonModal(null)}
          onSuccess={() => {
            setReasonModal(null);
            setNotice({ text: '异常工单已关闭（CLOSED），已刷新异常工单。' });
            resource.retry();
          }}
        />
      ) : null}

      {planOpen ? (
        <AnomalyPlanModal
          ticket={ticket}
          onClose={() => setPlanOpen(false)}
          onSuccess={() => {
            setPlanOpen(false);
            setNotice({ text: '异常计划已保存（仅保存不执行），已刷新异常工单。' });
            resource.retry();
          }}
        />
      ) : null}

      {directActionType ? (
        <AnomalyActionModal
          ticket={ticket}
          mode="direct"
          initialAction={directActionType}
          onClose={() => setDirectActionType(null)}
          onSuccess={handleActionOutcome}
        />
      ) : null}

      {proposalOpen ? (
        <AnomalyActionModal
          ticket={ticket}
          mode="proposal"
          initialAction="EXPEDITE_WAREHOUSE"
          onClose={() => setProposalOpen(false)}
          onSuccess={handleActionOutcome}
        />
      ) : null}
    </Space>
  );
}
