import { describe, expect, it } from 'vitest';
import type { Product, ProductVersion } from '@/api/types';
import {
  buildOpsProductsParams,
  canCheckProductComplianceStatus,
  canEditProductStatus,
  canManageProducts,
  canProposeOffline,
  canProposePriceChange,
  canProposePublish,
  canProposeRollback,
  centsToYuanInput,
  complianceStatusColor,
  complianceStatusLabel,
  isUuid,
  parseJsonObjectText,
  parseLines,
  parseOpsProductsParams,
  parseYuanToCents,
  productStatusColor,
  productStatusLabel,
  productVersionSourceLabel,
  publishProposalBlockReason,
  severityColor,
  severityLabel,
  sortProductVersionsDesc,
} from './opsProductUtils';

function product(patch: Partial<Product> = {}): Pick<Product, 'status' | 'compliance_status'> {
  return { status: 'DRAFT', compliance_status: 'PASS', ...patch };
}

describe('ops product utilities (D25)', () => {
  it('maps product/compliance/severity labels safely', () => {
    expect(productStatusLabel('PENDING_REVIEW')).toBe('待审批');
    expect(productStatusLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(productStatusColor('ONLINE')).toBe('green');
    expect(productStatusColor('UNKNOWN')).toBe('default');
    expect(complianceStatusLabel('PASS')).toBe('合规通过');
    expect(complianceStatusLabel(null)).toBe('未检查');
    expect(complianceStatusColor('FAIL')).toBe('red');
    expect(complianceStatusColor(null)).toBe('default');
    expect(severityLabel('HIGH')).toBe('高');
    expect(severityColor('MEDIUM')).toBe('orange');
    expect(productVersionSourceLabel('ROLLBACK')).toBe('版本回滚');
  });

  it('enforces D16/D25 role and product status/action matrix', () => {
    expect(canManageProducts('STORE_ADMIN')).toBe(true);
    expect(canManageProducts('OPS')).toBe(true);
    expect(canManageProducts('CS')).toBe(false);
    expect(canManageProducts('APPROVER')).toBe(false);
    expect(canManageProducts('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
    expect(canManageProducts(null)).toBe(false);

    for (const status of ['DRAFT', 'PENDING_REVIEW', 'APPROVED', 'REJECTED', 'OFFLINE', 'PUBLISH_FAILED']) {
      expect(canEditProductStatus(status)).toBe(true);
      expect(canCheckProductComplianceStatus(status)).toBe(true);
    }
    for (const status of ['PUBLISHING', 'ONLINE', 'DELETED']) {
      expect(canEditProductStatus(status)).toBe(false);
      expect(canCheckProductComplianceStatus(status)).toBe(false);
    }

    expect(canProposePublish(product({ status: 'DRAFT', compliance_status: 'PASS' }))).toBe(true);
    expect(canProposePublish(product({ status: 'OFFLINE', compliance_status: 'PASS' }))).toBe(true);
    expect(canProposePublish(product({ status: 'PUBLISH_FAILED', compliance_status: 'PASS' }))).toBe(true);
    expect(canProposePublish(product({ status: 'DRAFT', compliance_status: null }))).toBe(false);
    expect(canProposePublish(product({ status: 'DRAFT', compliance_status: 'FAIL' }))).toBe(false);
    expect(canProposePublish(product({ status: 'ONLINE', compliance_status: 'PASS' }))).toBe(false);
    expect(canProposePublish(product({ status: 'REJECTED', compliance_status: 'PASS' }))).toBe(false);
    expect(publishProposalBlockReason(product({ status: 'DRAFT', compliance_status: 'FAIL' }))).toContain('合规');
    expect(publishProposalBlockReason(product({ status: 'PENDING_REVIEW' }))).toContain('审批');
    expect(publishProposalBlockReason(product({ status: 'REJECTED' }))).toContain('编辑');
    expect(publishProposalBlockReason(product({ status: 'ONLINE' }))).toContain('已上架');
    expect(publishProposalBlockReason(product({ status: 'DRAFT', compliance_status: 'PASS' }))).toBeNull();

    expect(canProposePriceChange(product({ status: 'ONLINE' }))).toBe(true);
    expect(canProposePriceChange(product({ status: 'DRAFT' }))).toBe(false);
    expect(canProposeOffline(product({ status: 'ONLINE' }))).toBe(true);
    expect(canProposeOffline(product({ status: 'OFFLINE' }))).toBe(false);
    expect(canProposeRollback(product({ status: 'ONLINE' }))).toBe(true);
    expect(canProposeRollback(product({ status: 'OFFLINE' }))).toBe(true);
    expect(canProposeRollback(product({ status: 'DRAFT' }))).toBe(false);
  });

  it('parses/builds product URL state with enum/sort/paging whitelist', () => {
    const parsed = parseOpsProductsParams(
      new URLSearchParams('status=ONLINE&category_id=cat-1&keyword=手机&page=2&page_size=50&sort=created_at'),
    );
    expect(parsed).toEqual({
      status: 'ONLINE',
      categoryId: 'cat-1',
      keyword: '手机',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildOpsProductsParams(parsed).toString()).toBe(
      'status=ONLINE&category_id=cat-1&keyword=%E6%89%8B%E6%9C%BA&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseOpsProductsParams(
        new URLSearchParams('status=NOPE&page=0&page_size=999&sort=updated_at'),
      ),
    ).toEqual({
      status: '',
      categoryId: '',
      keyword: '',
      page: 1,
      pageSize: 100,
      sort: '-created_at',
    });
    expect(buildOpsProductsParams(parseOpsProductsParams(new URLSearchParams())).toString()).toBe('');
  });

  it('parses yuan/json/lines and sorts versions desc', () => {
    expect(parseYuanToCents('12.34')).toBe(1234);
    expect(parseYuanToCents('100')).toBe(10000);
    expect(parseYuanToCents('0')).toBe(0);
    expect(parseYuanToCents('12.345')).toBeNull();
    expect(parseYuanToCents('-1')).toBeNull();
    expect(parseYuanToCents('abc')).toBeNull();
    expect(centsToYuanInput(1999)).toBe('19.99');
    expect(centsToYuanInput(null)).toBe('');

    expect(parseJsonObjectText('')).toEqual({ value: null });
    expect(parseJsonObjectText('{"颜色":"蓝"}')).toEqual({ value: { 颜色: '蓝' } });
    expect(parseJsonObjectText('[]').error).toBeTruthy();
    expect(parseJsonObjectText('null').error).toBeTruthy();
    expect(parseJsonObjectText('bad').error).toBeTruthy();
    expect(parseLines(' a \n\n b ')).toEqual(['a', 'b']);
    expect(isUuid('11111111-1111-7111-8111-111111111111')).toBe(true);
    expect(isUuid('cat-1')).toBe(false);

    const versions: ProductVersion[] = [
      { version_no: 1, snapshot_json: {}, source: 'CREATE' },
      { version_no: 3, snapshot_json: {}, source: 'ROLLBACK' },
      { version_no: 2, snapshot_json: {}, source: 'DRAFT_EDIT' },
    ];
    expect(sortProductVersionsDesc(versions).map((v) => v.version_no)).toEqual([3, 2, 1]);
  });
});
