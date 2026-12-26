import { describe, expect, it } from 'vitest';
import {
  DEFAULT_INVENTORY_POLICY,
  buildOpsInventoryAlertsParams,
  buildOpsInventoryParams,
  buildOpsPurchaseOrdersParams,
  canAckAlert,
  canCloseAlert,
  canManageInventory,
  canReceivePurchaseOrder,
  formatAlertEvidence,
  inventoryAlertStatusColor,
  inventoryAlertStatusLabel,
  inventoryAlertTypeColor,
  inventoryAlertTypeLabel,
  parseNonNegativeInt,
  parseOpsInventoryAlertsParams,
  parseOpsInventoryParams,
  parseOpsPurchaseOrdersParams,
  parsePositiveInt,
  parseSignedInt,
  purchaseOrderStatusColor,
  purchaseOrderStatusLabel,
  remainingReceiptQuantity,
} from './opsInventoryUtils';

describe('ops inventory utilities (D25)', () => {
  it('maps labels/colors and role permissions', () => {
    expect(inventoryAlertTypeLabel('INVENTORY_INCONSISTENT')).toBe('库存不一致');
    expect(inventoryAlertTypeLabel('UNKNOWN')).toBe('UNKNOWN');
    expect(inventoryAlertTypeColor('OUT_OF_STOCK')).toBe('red');
    expect(inventoryAlertStatusLabel('ACKNOWLEDGED')).toBe('已确认');
    expect(inventoryAlertStatusColor('OPEN')).toBe('red');
    expect(inventoryAlertStatusColor('UNKNOWN')).toBe('default');
    expect(purchaseOrderStatusLabel('PARTIALLY_RECEIVED')).toBe('部分到货');
    expect(purchaseOrderStatusColor('RECEIVED')).toBe('green');
    expect(canManageInventory('STORE_ADMIN')).toBe(true);
    expect(canManageInventory('OPS')).toBe(true);
    expect(canManageInventory('CS')).toBe(false);
    expect(canManageInventory('APPROVER')).toBe(false);
    expect(canManageInventory('STORE_ADMIN', 'PLATFORM_ADMIN')).toBe(false);
  });

  it('enforces alert and purchase receipt state matrix', () => {
    expect(canAckAlert('OPEN')).toBe(true);
    expect(canAckAlert('ACKNOWLEDGED')).toBe(false);
    expect(canAckAlert('CLOSED')).toBe(false);
    expect(canCloseAlert('OPEN')).toBe(true);
    expect(canCloseAlert('ACKNOWLEDGED')).toBe(true);
    expect(canCloseAlert('CLOSED')).toBe(false);

    expect(remainingReceiptQuantity({ quantity: 100, received_quantity: 30 })).toBe(70);
    expect(remainingReceiptQuantity({ quantity: 10, received_quantity: 20 })).toBe(0);
    expect(
      canReceivePurchaseOrder({ status: 'ORDERED', quantity: 10, received_quantity: 0 }),
    ).toBe(true);
    expect(
      canReceivePurchaseOrder({ status: 'PARTIALLY_RECEIVED', quantity: 10, received_quantity: 10 }),
    ).toBe(false);
    expect(
      canReceivePurchaseOrder({ status: 'RECEIVED', quantity: 10, received_quantity: 10 }),
    ).toBe(false);
    expect(
      canReceivePurchaseOrder({ status: 'CANCELLED', quantity: 10, received_quantity: 0 }),
    ).toBe(false);
  });

  it('parses integers/defaults/evidence', () => {
    expect(parseNonNegativeInt('0')).toBe(0);
    expect(parseNonNegativeInt('12')).toBe(12);
    expect(parseNonNegativeInt('-1')).toBeNull();
    expect(parseNonNegativeInt('1.5')).toBeNull();
    expect(parseSignedInt('-5')).toBe(-5);
    expect(parseSignedInt('+5')).toBeNull();
    expect(parsePositiveInt('1')).toBe(1);
    expect(parsePositiveInt('0')).toBeNull();
    expect(DEFAULT_INVENTORY_POLICY).toMatchObject({
      safety_stock: 10,
      lead_time_days: 7,
      near_stockout_days: 3,
      slow_moving_days: 30,
    });
    expect(formatAlertEvidence({ threshold: 10 })).toContain('"threshold": 10');
  });

  it('parses/builds inventory, alert and purchase URL states', () => {
    const inv = parseOpsInventoryParams(
      new URLSearchParams('status=LOW_STOCK&sku_id=sku-1&page=2&page_size=50&sort=created_at'),
    );
    expect(inv).toEqual({
      alertType: 'LOW_STOCK',
      skuId: 'sku-1',
      page: 2,
      pageSize: 50,
      sort: 'created_at',
    });
    expect(buildOpsInventoryParams(inv).toString()).toBe(
      'status=LOW_STOCK&sku_id=sku-1&page=2&page_size=50&sort=created_at',
    );
    expect(
      parseOpsInventoryParams(new URLSearchParams('status=BAD&page=0&page_size=999&sort=bad')),
    ).toEqual({ alertType: '', skuId: '', page: 1, pageSize: 100, sort: '-created_at' });

    const alerts = parseOpsInventoryAlertsParams(
      new URLSearchParams('status=OPEN&alert_type=OUT_OF_STOCK&sku_id=sku-1&page=2&sort=created_at'),
    );
    expect(alerts).toEqual({
      status: 'OPEN',
      alertType: 'OUT_OF_STOCK',
      skuId: 'sku-1',
      page: 2,
      pageSize: 20,
      sort: 'created_at',
    });
    expect(buildOpsInventoryAlertsParams(alerts).toString()).toBe(
      'status=OPEN&alert_type=OUT_OF_STOCK&sku_id=sku-1&page=2&sort=created_at',
    );
    expect(
      parseOpsInventoryAlertsParams(new URLSearchParams('status=BAD&alert_type=BAD')),
    ).toMatchObject({ status: '', alertType: '' });

    const orders = parseOpsPurchaseOrdersParams(
      new URLSearchParams('status=ORDERED&sku_id=sku-1&page=2&page_size=100&sort=created_at'),
    );
    expect(orders).toEqual({
      status: 'ORDERED',
      skuId: 'sku-1',
      page: 2,
      pageSize: 100,
      sort: 'created_at',
    });
    expect(buildOpsPurchaseOrdersParams(orders).toString()).toBe(
      'status=ORDERED&sku_id=sku-1&page=2&page_size=100&sort=created_at',
    );
    expect(parseOpsPurchaseOrdersParams(new URLSearchParams('status=BAD'))).toMatchObject({
      status: '',
      skuId: '',
      page: 1,
      pageSize: 20,
      sort: '-created_at',
    });
  });
});
