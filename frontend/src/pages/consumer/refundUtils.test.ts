import { describe, expect, it } from 'vitest';
import type { Refund, ReturnOrder } from '@/api/types';
import {
  buildInspectionRequest,
  canCancelRefund,
  canOpsInspection,
  canOpsManualClose,
  canOpsReturnReceived,
  canSubmitReturnShipment,
  parseInspectionEvidenceText,
  refundReasonLabel,
  refundStatusColor,
  refundStatusLabel,
  refundTypeLabel,
} from './refundUtils';
import { buildOpsRefundsParams, parseOpsRefundsParams } from '../ops/opsRefundUtils';

function returnOrder(status: ReturnOrder['status']): ReturnOrder {
  return { id: 'return-1', refund_id: 'refund-1', status };
}

function refund(patch: Partial<Refund> = {}): Refund {
  return {
    id: 'refund-1',
    order_id: 'order-1',
    refund_type: 'RETURN_REFUND',
    status: 'AWAITING_RETURN',
    reason_code: 'QUALITY_ISSUE',
    amount_cents: 1000,
    return_order: returnOrder('CREATED'),
    ...patch,
  };
}

describe('refund utilities (D24)', () => {
  it('maps labels/colors safely', () => {
    expect(refundStatusLabel('AWAITING_RETURN')).toBe('待退货');
    expect(refundStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(refundStatusColor('SUCCEEDED')).toBe('green');
    expect(refundStatusColor('UNKNOWN')).toBe('default');
    expect(refundTypeLabel('RETURN_REFUND')).toBe('退货退款');
    expect(refundReasonLabel('QUALITY_ISSUE')).toBe('质量问题');
    expect(refundReasonLabel(null)).toBe('未填写');
  });

  it('applies consumer cancel and return shipment rules only in allowed states', () => {
    expect(canCancelRefund(refund({ status: 'PENDING_APPROVAL', return_order: null }))).toBe(true);
    expect(canCancelRefund(refund({ status: 'AWAITING_RETURN' }))).toBe(true);
    expect(canCancelRefund(refund({ status: 'AWAITING_RETURN', return_order: returnOrder('IN_TRANSIT') }))).toBe(false);
    expect(canCancelRefund(refund({ status: 'AWAITING_RETURN', return_order: null }))).toBe(false);
    expect(canCancelRefund(refund({ status: 'INSPECTING', return_order: returnOrder('INSPECTING') }))).toBe(false);
    expect(canCancelRefund(refund({ status: 'REFUNDING', return_order: returnOrder('PASSED') }))).toBe(false);
    expect(canCancelRefund(refund({ status: 'SUCCEEDED' }))).toBe(false);
    expect(canCancelRefund(refund({ status: 'REJECTED' }))).toBe(false);

    expect(canSubmitReturnShipment(refund({ status: 'AWAITING_RETURN' }))).toBe(true);
    expect(canSubmitReturnShipment(refund({ status: 'AWAITING_RETURN', return_order: returnOrder('IN_TRANSIT') }))).toBe(false);
    expect(canSubmitReturnShipment(refund({ status: 'PENDING_APPROVAL', return_order: null }))).toBe(false);
    expect(canSubmitReturnShipment(refund({ status: 'INSPECTING', return_order: returnOrder('INSPECTING') }))).toBe(false);
  });

  it('enforces D24 ops role and status matrix', () => {
    const awaiting = refund({ status: 'AWAITING_RETURN', return_order: returnOrder('CREATED') });
    const awaitingTransit = refund({ status: 'AWAITING_RETURN', return_order: returnOrder('IN_TRANSIT') });
    const awaitingAfterReceived = refund({ status: 'AWAITING_RETURN', return_order: returnOrder('RECEIVED') });
    expect(canOpsReturnReceived(awaiting, 'STORE_ADMIN')).toBe(true);
    expect(canOpsReturnReceived(awaiting, 'OPS')).toBe(true);
    expect(canOpsReturnReceived(awaiting, 'CS')).toBe(true);
    expect(canOpsReturnReceived(awaiting, 'APPROVER')).toBe(false);
    expect(canOpsReturnReceived(awaitingTransit, 'OPS')).toBe(true);
    expect(canOpsReturnReceived(awaitingAfterReceived, 'STORE_ADMIN')).toBe(false);
    expect(canOpsReturnReceived(refund({ status: 'INSPECTING', return_order: returnOrder('INSPECTING') }), 'STORE_ADMIN')).toBe(false);
    expect(canOpsReturnReceived(awaiting, 'STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canOpsReturnReceived(awaiting, null)).toBe(false);

    const inspecting = refund({ status: 'INSPECTING', return_order: returnOrder('INSPECTING') });
    expect(canOpsInspection(inspecting, 'STORE_ADMIN')).toBe(true);
    expect(canOpsInspection(inspecting, 'OPS')).toBe(true);
    expect(canOpsInspection(inspecting, 'CS')).toBe(false);
    expect(canOpsInspection(inspecting, 'APPROVER')).toBe(false);
    expect(canOpsInspection(inspecting, 'STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canOpsInspection(refund({ status: 'INSPECTING', return_order: returnOrder('RECEIVED') }), 'STORE_ADMIN')).toBe(false);
    expect(canOpsInspection(refund({ status: 'REFUNDING', return_order: returnOrder('PASSED') }), 'STORE_ADMIN')).toBe(false);

    const refunding = refund({ status: 'REFUNDING', return_order: returnOrder('PASSED') });
    const failed = refund({ status: 'FAILED', return_order: returnOrder('FAILED') });
    expect(canOpsManualClose(refunding, 'STORE_ADMIN')).toBe(true);
    expect(canOpsManualClose(refunding, 'OPS')).toBe(true);
    expect(canOpsManualClose(refunding, 'APPROVER')).toBe(true);
    expect(canOpsManualClose(refunding, 'CS')).toBe(false);
    expect(canOpsManualClose(failed, 'STORE_ADMIN')).toBe(true);
    expect(canOpsManualClose(failed, 'APPROVER')).toBe(true);
    expect(canOpsManualClose(refunding, 'STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canOpsManualClose(refund({ status: 'SUCCEEDED', return_order: returnOrder('PASSED') }), 'STORE_ADMIN')).toBe(false);
    expect(canOpsManualClose(refund({ status: 'AWAITING_RETURN' }), 'STORE_ADMIN')).toBe(false);
  });

  it('validates inspection notes and optional JSON object evidence', () => {
    expect(buildInspectionRequest('PASS', '   ', '')).toEqual({ error: '请填写质检备注' });
    expect(buildInspectionRequest('PASS', 'x'.repeat(2001), '')).toEqual({
      error: '质检备注不能超过 2000 个字符',
    });
    expect(parseInspectionEvidenceText('[]')).toEqual({ error: '证据必须是 JSON 对象' });
    expect(parseInspectionEvidenceText('null')).toEqual({ error: '证据必须是 JSON 对象' });
    expect(parseInspectionEvidenceText('not-json')).toEqual({
      error: '证据必须是合法的 JSON 对象',
    });
    expect(parseInspectionEvidenceText('   ')).toEqual({});
    expect(parseInspectionEvidenceText('{"photos":["/seed/a.svg"]}')).toEqual({
      evidence: { photos: ['/seed/a.svg'] },
    });
    expect(buildInspectionRequest('PASS', '  外观正常  ', '')).toEqual({
      body: { result: 'PASS', notes: '外观正常' },
    });
    expect(
      buildInspectionRequest('FAIL', '包装破损', '{"photos":["/seed/a.svg"]}'),
    ).toEqual({
      body: {
        result: 'FAIL',
        notes: '包装破损',
        evidence: { photos: ['/seed/a.svg'] },
      },
    });
  });

  it('parses/builds ops refunds URL state with defaults and enum whitelist', () => {
    const parsed = parseOpsRefundsParams(
      new URLSearchParams(
        'status=FAILED&refund_type=COMPENSATION&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
      ),
    );
    expect(parsed).toEqual({
      status: 'FAILED',
      refundType: 'COMPENSATION',
      from: '2026-12-01',
      to: '2026-12-31',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildOpsRefundsParams(parsed).toString()).toBe(
      'status=FAILED&refund_type=COMPENSATION&from=2026-12-01&to=2026-12-31&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseOpsRefundsParams(
        new URLSearchParams('status=NOPE&refund_type=NOPE&page=0&page_size=999&sort=updated_at'),
      ),
    ).toEqual({
      status: '',
      refundType: '',
      from: '',
      to: '',
      page: 1,
      pageSize: 100,
      sort: '-created_at',
    });
    expect(buildOpsRefundsParams(parseOpsRefundsParams(new URLSearchParams())).toString()).toBe('');
  });
});
