import { describe, expect, it } from 'vitest';
import {
  AD_CSV_HEADER,
  adAnomalyTypeLabel,
  adCampaignStatusLabel,
  adImportModeLabel,
  adImportStatusColor,
  adImportStatusLabel,
  buildAdCampaignsParams,
  buildAdFindingsParams,
  buildAdImportsParams,
  canAdjustCampaignBudget,
  canApplyImport,
  canManageAds,
  canPauseCampaign,
  canRejectImport,
  canResumeCampaign,
  collectZeroDenominatorMarkers,
  findingStatusLabel,
  isValidDateTimeText,
  parseAdCampaignsParams,
  parseAdFindingsParams,
  parseAdImportsParams,
  parseRoasInput,
} from './adsUtils';
import {
  buildConsumerSupportParams,
  buildNotificationListParams,
  buildOpsSupportParams,
  canAssignSupportTicket,
  canCloseSupportTicket,
  canReplySupportTicket,
  canResolveSupportTicket,
  canSendSupportMessage,
  canTransferSupportTicket,
  isSupportUuid,
  notificationStatusColor,
  parseConsumerSupportParams,
  parseNotificationListParams,
  parseOpsSupportParams,
  supportIntentLabel,
  supportMessageStatusLabel,
  supportPriorityLabel,
  supportSenderTypeLabel,
  supportTicketStatusLabel,
  validateSupportContent,
  validateSupportReason,
} from './supportUtils';
import {
  anomalyActionStatusLabel,
  anomalyActionTypeLabel,
  anomalyPriorityLabel,
  anomalyTicketStatusColor,
  anomalyTicketStatusLabel,
  anomalyTypeLabel,
  buildAnomaliesParams,
  canAckAnomaly,
  canAckAnomalyStatus,
  canCloseAnomaly,
  canExecuteAnomalyActions,
  canModifyAnomalyStatus,
  canProposeAnomalyAction,
  canSaveAnomalyPlan,
  canScanAnomalies,
  canTakeoverAnomaly,
  parseAnomaliesParams,
} from './anomalyUtils';
import { buildAuditLogsParams, parseAuditLogsParams } from './auditUtils';

describe('D26 ads utilities', () => {
  it('maps labels and permissions/state matrix', () => {
    expect(adCampaignStatusLabel('ACTIVE')).toBe('投放中');
    expect(adCampaignStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(adImportStatusLabel('CONFIRM_PENDING')).toBe('待审批确认');
    expect(adImportStatusColor('APPLIED')).toBe('green');
    expect(adImportModeLabel('OVERWRITE')).toBe('覆盖已有数据');
    expect(adAnomalyTypeLabel('LOW_ROAS')).toBe('低 ROAS');
    expect(findingStatusLabel('ACKNOWLEDGED')).toBe('已确认');
    expect(AD_CSV_HEADER).toContain('campaign_id,stat_date,impressions');

    expect(canManageAds('STORE_ADMIN')).toBe(true);
    expect(canManageAds('OPS')).toBe(true);
    expect(canManageAds('CS')).toBe(false);
    expect(canManageAds('APPROVER')).toBe(false);
    expect(canManageAds('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);

    expect(canPauseCampaign('ACTIVE')).toBe(true);
    expect(canPauseCampaign('PAUSED')).toBe(false);
    expect(canAdjustCampaignBudget('ACTIVE')).toBe(true);
    expect(canAdjustCampaignBudget('PAUSED')).toBe(true);
    expect(canAdjustCampaignBudget('DRAFT')).toBe(false);
    expect(canResumeCampaign('PAUSED')).toBe(true);
    expect(canResumeCampaign('ACTIVE')).toBe(false);
    expect(canApplyImport('READY')).toBe(true);
    expect(canApplyImport('CONFIRM_PENDING')).toBe(false);
    expect(canRejectImport('READY')).toBe(true);
    expect(canRejectImport('CONFIRM_PENDING')).toBe(true);
    expect(canRejectImport('APPLIED')).toBe(false);
  });

  it('parses ROAS/date and zero-denominator markers', () => {
    expect(parseRoasInput('3.5')).toBe(3.5);
    expect(parseRoasInput('0')).toBe(0);
    expect(parseRoasInput('-1')).toBeNull();
    expect(parseRoasInput('abc')).toBeNull();
    expect(parseRoasInput('')).toBeNull();
    expect(isValidDateTimeText('2027-01-01T00:00:00Z')).toBe(true);
    expect(isValidDateTimeText('bad')).toBe(false);

    expect(
      collectZeroDenominatorMarkers({ impressions: 0, clicks: 0, spend_cents: 0 }),
    ).toEqual(['NO_IMPRESSIONS', 'NO_CLICKS', 'NO_SPEND']);
    expect(
      collectZeroDenominatorMarkers({ impressions: 100, clicks: 5, spend_cents: 1000 }),
    ).toEqual([]);
    expect(
      collectZeroDenominatorMarkers({
        impressions: 0,
        clicks: 0,
        spend_cents: 100,
        zero_denominators: ['NO_IMPRESSIONS', 'NO_CLICKS'],
      }),
    ).toEqual(['NO_IMPRESSIONS', 'NO_CLICKS']);
  });

  it('parses/builds ads URL states with enum/paging/sort whitelist', () => {
    const campaigns = parseAdCampaignsParams(
      new URLSearchParams('status=ACTIVE&product_id=product-1&page=2&page_size=50&sort=created_at'),
    );
    expect(campaigns).toEqual({
      status: 'ACTIVE',
      productId: 'product-1',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildAdCampaignsParams(campaigns).toString()).toBe(
      'status=ACTIVE&product_id=product-1&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseAdCampaignsParams(new URLSearchParams('status=BAD&page=0&page_size=999&sort=bad')),
    ).toEqual({ status: '', productId: '', page: 1, pageSize: 100, sort: '-created_at' });

    const findings = parseAdFindingsParams(
      new URLSearchParams('campaign_id=campaign-1&status=OPEN&anomaly_type=LOW_ROAS&page=2&sort=created_at'),
    );
    expect(findings).toEqual({
      campaignId: 'campaign-1',
      status: 'OPEN',
      anomalyType: 'LOW_ROAS',
      page: 2,
      pageSize: 20,
      sort: 'created_at',
    });
    expect(buildAdFindingsParams(findings).toString()).toBe(
      'campaign_id=campaign-1&status=OPEN&anomaly_type=LOW_ROAS&page=2&sort=created_at',
    );

    const imports = parseAdImportsParams(
      new URLSearchParams('status=READY&page=2&page_size=20&sort=-created_at'),
    );
    expect(imports).toEqual({ status: 'READY', page: 2, pageSize: 20, sort: '-created_at' });
    expect(buildAdImportsParams(imports).toString()).toBe('status=READY&page=2');
  });
});

describe('D26 support/notification utilities', () => {
  it('maps labels and enforces D26 support role matrix', () => {
    expect(supportTicketStatusLabel('MANUAL')).toBe('人工处理');
    expect(supportIntentLabel('REFUND_RETURN')).toBe('退款/退货');
    expect(supportIntentLabel(null)).toBe('未分类');
    expect(supportPriorityLabel('P1')).toBe('P1 紧急');
    expect(supportSenderTypeLabel('STAFF')).toBe('客服');
    expect(supportMessageStatusLabel('SENT')).toBe('已发送');
    expect(notificationStatusColor('READ')).toBe('green');

    for (const role of ['STORE_ADMIN', 'OPS', 'CS'] as const) {
      expect(canSendSupportMessage(role)).toBe(true);
      expect(canAssignSupportTicket(role)).toBe(true);
      expect(canTransferSupportTicket(role)).toBe(true);
    }
    expect(canSendSupportMessage('APPROVER')).toBe(false);
    expect(canAssignSupportTicket('APPROVER')).toBe(false);
    expect(canTransferSupportTicket('APPROVER')).toBe(false);
    expect(canSendSupportMessage('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);

    for (const role of ['STORE_ADMIN', 'OPS', 'CS', 'APPROVER'] as const) {
      expect(canResolveSupportTicket(role)).toBe(true);
      expect(canCloseSupportTicket(role)).toBe(true);
    }
    expect(canResolveSupportTicket('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canCloseSupportTicket('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canReplySupportTicket('OPEN')).toBe(true);
    expect(canReplySupportTicket('CLOSED')).toBe(false);
  });

  it('validates support content/reason/UUID and URL states', () => {
    expect(validateSupportContent('  ')).toEqual({ error: '请输入消息内容' });
    expect(validateSupportContent(' 你好 ')).toEqual({ value: '你好' });
    expect(validateSupportContent('x'.repeat(5001)).error).toContain('5000');
    expect(validateSupportContent('', '请输入工单内容')).toEqual({ error: '请输入工单内容' });
    expect(validateSupportReason('  ', true)).toEqual({ error: '请填写原因' });
    expect(validateSupportReason('', false)).toEqual({ value: '' });
    expect(validateSupportReason('x'.repeat(513), true).error).toContain('512');
    expect(isSupportUuid('11111111-1111-7111-8111-111111111111')).toBe(true);
    expect(isSupportUuid('order-1')).toBe(false);

    const consumer = parseConsumerSupportParams(
      new URLSearchParams('page=2&page_size=50&sort=created_at'),
    );
    expect(consumer).toEqual({ page: 2, pageSize: 50, sort: 'created_at' });
    expect(buildConsumerSupportParams(consumer).toString()).toBe(
      'page=2&page_size=50&sort=created_at',
    );

    const ops = parseOpsSupportParams(
      new URLSearchParams('status=OPEN&priority=P1&intent=LOGISTICS&page=2&sort=created_at'),
    );
    expect(ops).toEqual({
      status: 'OPEN',
      priority: 'P1',
      intent: 'LOGISTICS',
      page: 2,
      pageSize: 20,
      sort: 'created_at',
    });
    expect(buildOpsSupportParams(ops).toString()).toBe(
      'status=OPEN&priority=P1&intent=LOGISTICS&page=2&sort=created_at',
    );
    expect(
      parseOpsSupportParams(new URLSearchParams('status=BAD&priority=BAD&intent=BAD')),
    ).toMatchObject({ status: '', priority: '', intent: '' });

    const notif = parseNotificationListParams(
      new URLSearchParams('status=SENT&page=2&page_size=50&sort=created_at'),
    );
    expect(notif).toEqual({ status: 'SENT', page: 2, pageSize: 50, sort: 'created_at' });
    expect(buildNotificationListParams(notif).toString()).toBe(
      'status=SENT&page=2&page_size=50&sort=created_at',
    );
    expect(buildNotificationListParams(parseNotificationListParams(new URLSearchParams())).toString()).toBe('');
  });
});

describe('D26 anomaly/audit utilities', () => {
  it('maps labels and enforces D26 anomaly role matrix and states', () => {
    expect(anomalyTypeLabel('LATE_SHIPMENT')).toBe('延迟发货');
    expect(anomalyTicketStatusLabel('PENDING_APPROVAL')).toBe('待审批');
    expect(anomalyTicketStatusColor('CLOSED')).toBe('green');
    expect(anomalyActionStatusLabel('EXECUTED')).toBe('已执行');
    expect(anomalyActionTypeLabel('EXPEDITE_WAREHOUSE')).toBe('催仓');
    expect(anomalyPriorityLabel('P1')).toBe('P1 紧急');

    for (const role of ['STORE_ADMIN', 'OPS'] as const) {
      expect(canScanAnomalies(role)).toBe(true);
      expect(canAckAnomaly(role)).toBe(true);
      expect(canSaveAnomalyPlan(role)).toBe(true);
      expect(canTakeoverAnomaly(role)).toBe(true);
      expect(canCloseAnomaly(role)).toBe(true);
      expect(canExecuteAnomalyActions(role)).toBe(true);
      expect(canProposeAnomalyAction(role)).toBe(true);
    }
    expect(canScanAnomalies('CS')).toBe(false);
    expect(canAckAnomaly('CS')).toBe(false);
    expect(canSaveAnomalyPlan('CS')).toBe(false);
    expect(canTakeoverAnomaly('CS')).toBe(false);
    expect(canCloseAnomaly('CS')).toBe(false);
    expect(canExecuteAnomalyActions('CS')).toBe(true);
    expect(canProposeAnomalyAction('CS')).toBe(false);
    expect(canTakeoverAnomaly('APPROVER')).toBe(true);
    expect(canCloseAnomaly('APPROVER')).toBe(true);
    expect(canExecuteAnomalyActions('APPROVER')).toBe(false);
    expect(canProposeAnomalyAction('APPROVER')).toBe(false);
    for (const check of [
      canScanAnomalies,
      canAckAnomaly,
      canSaveAnomalyPlan,
      canTakeoverAnomaly,
      canCloseAnomaly,
      canExecuteAnomalyActions,
      canProposeAnomalyAction,
    ]) {
      expect(check('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    }

    expect(canAckAnomalyStatus('OPEN')).toBe(true);
    expect(canAckAnomalyStatus('ANALYZING')).toBe(false);
    expect(canModifyAnomalyStatus('OPEN')).toBe(true);
    expect(canModifyAnomalyStatus('CLOSED')).toBe(false);
  });

  it('parses/builds anomaly and audit URL states', () => {
    const anomalies = parseAnomaliesParams(
      new URLSearchParams(
        'status=OPEN&anomaly_type=LATE_SHIPMENT&risk_level=HIGH&priority=P1&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
      ),
    );
    expect(anomalies).toEqual({
      status: 'OPEN',
      anomalyType: 'LATE_SHIPMENT',
      riskLevel: 'HIGH',
      priority: 'P1',
      from: '2026-12-01',
      to: '2026-12-31',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildAnomaliesParams(anomalies).toString()).toBe(
      'status=OPEN&anomaly_type=LATE_SHIPMENT&risk_level=HIGH&priority=P1&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseAnomaliesParams(
        new URLSearchParams('status=BAD&anomaly_type=BAD&risk_level=BAD&priority=BAD&page=0&page_size=999&sort=bad'),
      ),
    ).toMatchObject({
      status: '',
      anomalyType: '',
      riskLevel: '',
      priority: '',
      page: 1,
      pageSize: 100,
      sort: '-created_at',
    });

    const audit = parseAuditLogsParams(
      new URLSearchParams(
        'biz_type=order&biz_id=biz-1&action=SHIP&actor_type=USER&actor_id=user-1&trace_id=trace-1&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
      ),
    );
    expect(audit).toEqual({
      bizType: 'order',
      bizId: 'biz-1',
      action: 'SHIP',
      actorType: 'USER',
      actorId: 'user-1',
      traceId: 'trace-1',
      from: '2026-12-01',
      to: '2026-12-31',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildAuditLogsParams(audit).toString()).toBe(
      'biz_type=order&biz_id=biz-1&action=SHIP&actor_type=USER&actor_id=user-1&trace_id=trace-1&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
    );
    expect(buildAuditLogsParams(parseAuditLogsParams(new URLSearchParams())).toString()).toBe('');
  });
});
