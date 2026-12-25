import { useEffect, useState } from 'react';
import { Alert, Button, Modal, Select, Space, Typography } from 'antd';
import { Link } from 'react-router-dom';
import { consumerApi } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Address, Order } from '@/api/types';
import { useConsumerResource } from '../useConsumerResource';
import { formatAddress } from '../consumerUtils';

export interface OrderAddressModalProps {
  orderId: string;
  currentAddressId?: string;
  onClose: () => void;
  onUpdated: (order: Order) => void;
}

export function OrderAddressModal({
  orderId,
  currentAddressId,
  onClose,
  onUpdated,
}: OrderAddressModalProps) {
  const addressesResource = useConsumerResource(`order-addresses:${orderId}`, (signal) =>
    consumerApi.listAddresses({ page: 1, page_size: 100 }, { signal }),
  );
  const [selectedId, setSelectedId] = useState(currentAddressId ?? '');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<unknown>(null);

  useEffect(() => {
    const addresses = addressesResource.data?.items ?? [];
    if (!addresses.length) return;
    setSelectedId((previous) => {
      if (previous && addresses.some((address) => address.id === previous)) return previous;
      if (currentAddressId && addresses.some((address) => address.id === currentAddressId)) {
        return currentAddressId;
      }
      return addresses.find((address) => address.is_default)?.id ?? addresses[0].id;
    });
  }, [addressesResource.data, currentAddressId]);

  const submit = async () => {
    if (!selectedId || saving) return;
    setSaving(true);
    setError(null);
    try {
      const updated = await consumerApi.updateOrderAddress(orderId, selectedId);
      onUpdated(updated);
      onClose();
    } catch (caught) {
      setError(caught);
    } finally {
      setSaving(false);
    }
  };

  const addresses: Address[] = addressesResource.data?.items ?? [];

  return (
    <Modal
      open
      title="修改订单收货地址"
      onCancel={saving ? undefined : onClose}
      footer={
        <Space>
          <Button onClick={onClose} disabled={saving}>
            取消
          </Button>
          <Button
            type="primary"
            data-testid="order-address-submit"
            loading={saving}
            disabled={saving || !selectedId || addresses.length === 0}
            onClick={() => void submit()}
          >
            保存地址
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        {error ? (
          <Alert
            type="error"
            showIcon
            data-testid="order-address-error"
            message="修改地址失败"
            description={errorMessage(error)}
          />
        ) : null}
        {addressesResource.loading ? (
          <Typography.Text type="secondary">正在加载地址…</Typography.Text>
        ) : null}
        {addressesResource.error ? (
          <Alert
            type="error"
            showIcon
            message="地址加载失败"
            description={errorMessage(addressesResource.error)}
          />
        ) : null}
        {!addressesResource.loading && !addressesResource.error && addresses.length === 0 ? (
          <Space direction="vertical">
            <Typography.Text type="secondary">还没有可用收货地址。</Typography.Text>
            <Link to="/addresses">
              <Button size="small">去新增地址</Button>
            </Link>
          </Space>
        ) : null}
        {addresses.length > 0 ? (
          <Select
            aria-label="选择订单收货地址"
            data-testid="order-address-select"
            value={selectedId || undefined}
            options={addresses.map((address) => ({
              value: address.id,
              label: `${address.recipient} ${address.phone} ${formatAddress(address)}`,
            }))}
            onChange={setSelectedId}
            style={{ width: '100%' }}
          />
        ) : null}
      </Space>
    </Modal>
  );
}
