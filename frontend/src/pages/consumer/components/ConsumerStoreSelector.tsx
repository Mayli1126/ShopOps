import { Select, Space, Typography } from 'antd';
import { catalogApi } from '@/api/catalog';
import { errorMessage } from '@/api/errors';
import { StateView } from '@/components/states/StateView';
import { useConsumerResource } from '../useConsumerResource';

export interface ConsumerStoreSelectorProps {
  value: string;
  onChange: (storeId: string) => void;
}

export function ConsumerStoreSelector({ value, onChange }: ConsumerStoreSelectorProps) {
  const storesResource = useConsumerResource('consumer-stores', (signal) =>
    catalogApi.listStores({ page: 1, page_size: 100 }, { signal }),
  );

  if (storesResource.loading) {
    return <StateView kind="loading" description="正在加载可浏览店铺…" />;
  }

  if (storesResource.error) {
    return (
      <StateView
        kind="error"
        title="店铺列表加载失败"
        description={errorMessage(storesResource.error)}
        error={storesResource.error instanceof Error ? storesResource.error : null}
        onRetry={storesResource.retry}
      />
    );
  }

  const stores = storesResource.data?.items ?? [];
  if (stores.length === 0) {
    return (
      <StateView
        kind="empty"
        title="暂无可浏览店铺"
        description="当前没有已启用的店铺，请稍后再试。"
      />
    );
  }

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        请选择要操作的店铺；购物车与结算按单店铺处理。
      </Typography.Paragraph>
      <Select
        aria-label="选择店铺"
        data-testid="consumer-store-selector"
        placeholder="请选择店铺"
        value={value || undefined}
        options={stores.map((store) => ({ value: store.id, label: store.name }))}
        onChange={onChange}
        style={{ minWidth: 240 }}
      />
    </Space>
  );
}
