import { describe, expect, it } from 'vitest';
import {
  approvalBizTypeLabel,
  approvalEventLabel,
  approvalModeLabel,
  approvalRiskLabel,
  approvalStatusLabel,
  buildApprovalListParams,
  displayUserName,
  formatSanitizedJson,
  isApprovalTerminal,
  parseApprovalListParams,
  sanitizeApprovalText,
  sanitizeApprovalValue,
} from './approvalUtils';

describe('approval utilities', () => {
  it('maps approval enums and formats safe display names', () => {
    expect(approvalModeLabel('APPROVAL')).toBe('审批（APPROVAL）');
    expect(approvalModeLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(approvalStatusLabel('PENDING')).toBe('待处理');
    expect(approvalStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(approvalRiskLabel('HIGH')).toBe('高风险');
    expect(approvalBizTypeLabel('product')).toBe('商品');
    expect(approvalEventLabel('EXECUTION_RETRY_SCHEDULED')).toBe('执行重试已调度');
    expect(isApprovalTerminal('EXECUTED')).toBe(true);
    expect(isApprovalTerminal('PENDING')).toBe(false);
    expect(displayUserName('申请人甲', 'user-1')).toBe('申请人甲');
    expect(displayUserName(null, 'user-1', 'user-1')).toBe('当前用户');
    expect(displayUserName(null, 'user-1')).toBe('user-1');
    expect(displayUserName(null, null)).toBe('系统');
  });

  it('parses/builds URL state with whitelist validation and defaults omitted', () => {
    expect(parseApprovalListParams(new URLSearchParams())).toEqual({
      status: '',
      mode: '',
      bizType: '',
      page: 1,
      pageSize: 20,
      sort: '-created_at',
    });
    expect(
      parseApprovalListParams(
        new URLSearchParams({
          status: 'PENDING',
          mode: 'APPROVAL',
          biz_type: 'product',
          page: '3',
          page_size: '500',
          sort: 'expires_at',
        }),
      ),
    ).toEqual({
      status: 'PENDING',
      mode: 'APPROVAL',
      bizType: 'product',
      page: 3,
      pageSize: 100,
      sort: '-created_at',
    });
    const defaults = parseApprovalListParams(new URLSearchParams());
    expect(buildApprovalListParams(defaults).toString()).toBe('');
    expect(
      buildApprovalListParams({
        status: 'PENDING',
        mode: 'APPROVAL',
        bizType: 'order',
        page: 2,
        pageSize: 50,
        sort: 'created_at',
      }).toString(),
    ).toBe('status=PENDING&mode=APPROVAL&biz_type=order&page=2&page_size=50&sort=created_at');
  });

  it('redacts secrets, tokens, prompt text and PII recursively', () => {
    const sanitized = sanitizeApprovalValue({
      product_id: 'product-1',
      token: 'secret-token',
      nested: {
        password: 'pass',
        api_key: 'key',
        privateKey: 'pk',
        prompt: 'hidden prompt',
        recipient: '张三',
        phone: '13800138000',
        email: 'alice@example.com',
        id_card: '330102199001011234',
        address: '西湖区文三路 1 号',
        note: '联系 13900139000 / bob@example.com',
      },
      list: [{ authorization: 'Bearer abc' }, 'ok'],
    }) as Record<string, unknown>;
    expect(sanitized.product_id).toBe('product-1');
    expect(sanitized.token).toBe('[已脱敏]');
    expect(sanitized.nested).toMatchObject({
      password: '[已脱敏]',
      api_key: '[已脱敏]',
      privateKey: '[已脱敏]',
      prompt: '[已脱敏]',
      phone: '138****8000',
      email: 'a***@example.com',
      recipient: '张***',
      address: '西***',
      note: '联系 139****9000 / b***@example.com',
    });
    expect(JSON.stringify(sanitized)).not.toContain('secret-token');
    expect(JSON.stringify(sanitized)).not.toContain('13800138000');
    expect(JSON.stringify(sanitized)).not.toContain('alice@example.com');
    expect(JSON.stringify(sanitized)).not.toContain('hidden prompt');
    expect((sanitized.list as unknown[])[0]).toEqual({ authorization: '[已脱敏]' });
  });

  it('formats sanitized JSON and text safely', () => {
    const text = formatSanitizedJson({ token: 'abc', count: 2 });
    expect(JSON.parse(text)).toEqual({ token: '[已脱敏]', count: 2 });
    expect(formatSanitizedJson(null)).toBe('');
    expect(sanitizeApprovalText('手机号 13800138000')).toBe('手机号 138****8000');
    expect(sanitizeApprovalText(null)).toBe('');
  });
});
