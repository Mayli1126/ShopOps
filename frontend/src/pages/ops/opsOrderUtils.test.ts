import { describe, expect, it } from 'vitest';
import {
  buildOpsOrdersParams,
  opsRiskColor,
  opsRiskLabel,
  parseOpsOrdersParams,
} from './opsOrderUtils';

describe('ops order utilities', () => {
  it('parses/builds URL state with validated enums and created_at sort whitelist', () => {
    expect(parseOpsOrdersParams(new URLSearchParams())).toEqual({
      status: '',
      riskLevel: '',
      from: '',
      to: '',
      page: 1,
      pageSize: 20,
      sort: '-created_at',
    });
    expect(
      parseOpsOrdersParams(
        new URLSearchParams({
          status: 'PAID',
          risk_level: 'HIGH',
          page: '3',
          page_size: '500',
          sort: 'expires_at',
        }),
      ),
    ).toEqual({
      status: 'PAID',
      riskLevel: 'HIGH',
      from: '',
      to: '',
      page: 3,
      pageSize: 100,
      sort: '-created_at',
    });
    expect(buildOpsOrdersParams(parseOpsOrdersParams(new URLSearchParams())).toString()).toBe('');
    expect(
      buildOpsOrdersParams({
        status: 'PAID',
        riskLevel: 'LOW',
        from: '2026-01-01T00:00:00Z',
        to: '2026-01-31T00:00:00Z',
        page: 2,
        pageSize: 50,
        sort: 'created_at',
      }).toString(),
    ).toBe(
      'status=PAID&risk_level=LOW&from=2026-01-01T00%3A00%3A00Z&to=2026-01-31T00%3A00%3A00Z&page=2&page_size=50&sort=created_at',
    );
  });

  it('maps risk labels and colors with unknown fallback', () => {
    expect(opsRiskLabel('HIGH')).toBe('高风险');
    expect(opsRiskLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(opsRiskLabel(null)).toBe('未标注');
    expect(opsRiskColor('MEDIUM')).toBe('orange');
    expect(opsRiskColor('UNKNOWN')).toBe('default');
  });
});
