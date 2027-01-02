import { Select, Tag } from 'antd';
import { ShopOutlined } from '@ant-design/icons';
import { useAuthStore } from '@/auth/authStore';

export function StoreSwitcher() {
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const selectStore = useAuthStore((state) => state.selectStore);

  if (stores.length === 0) {
    return (
      <Tag
        icon={<ShopOutlined />}
        style={{
          margin: 0,
          background: '#fafafa',
          borderColor: '#e4e4e7',
          color: '#71717a',
          borderRadius: 6,
        }}
      >
        未加入店铺
      </Tag>
    );
  }

  return (
    <span style={{ display: 'inline-flex', alignItems: 'center', gap: 8, color: '#71717a' }}>
      <ShopOutlined style={{ fontSize: 13 }} />
      <Select
        aria-label="切换店铺"
        size="small"
        value={selectedStoreId ?? undefined}
        placeholder="选择店铺"
        style={{ minWidth: 210 }}
        onChange={selectStore}
        options={stores.map((store) => ({
          value: store.storeId,
          label: `${store.name}（${store.role}）`,
        }))}
      />
    </span>
  );
}
