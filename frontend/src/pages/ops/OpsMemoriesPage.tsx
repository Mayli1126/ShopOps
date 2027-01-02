import { useCallback, useEffect, useState } from 'react';
import { DatabaseOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Empty,
  Form,
  Input,
  InputNumber,
  Modal,
  Pagination,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
  message,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import {
  memoriesApi,
  type AgentMemoryItem,
  type MemoryStatus,
  type MemoryType,
} from '@/api/memories';
import { errorMessage } from '@/api/errors';
import { isPlatformAdmin, selectedStoreRole } from '@/auth/access';
import { useAuthStore } from '@/auth/authStore';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import {
  MEMORY_STATUS_COLORS,
  MEMORY_STATUS_LABELS,
  MEMORY_TYPE_LABELS,
  formatDateTime,
} from './agentUtils';

const TYPE_OPTIONS = (Object.entries(MEMORY_TYPE_LABELS) as [MemoryType, string][]).map(
  ([value, label]) => ({ value, label }),
);

const STATUS_OPTIONS = (Object.entries(MEMORY_STATUS_LABELS) as [MemoryStatus, string][]).map(
  ([value, label]) => ({ value, label }),
);

interface MemoryFormValues {
  memory_type: MemoryType;
  content: string;
  confidence: number;
  status?: MemoryStatus;
}

export function OpsMemoriesPage() {
  usePageTitle('长期记忆 - ShopOps 运营端', '管理本店运营偏好与错例复盘记忆。');
  const user = useAuthStore((state) => state.user);
  const stores = useAuthStore((state) => state.stores);
  const selectedStoreId = useAuthStore((state) => state.selectedStoreId);
  const platformAdmin = isPlatformAdmin(user?.platform_role);
  const storeRole = selectedStoreRole(stores, selectedStoreId);
  const canManage = storeRole === 'STORE_ADMIN' || storeRole === 'OPS';

  const [items, setItems] = useState<AgentMemoryItem[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(10);
  const [typeFilter, setTypeFilter] = useState<MemoryType | undefined>();
  const [statusFilter, setStatusFilter] = useState<MemoryStatus | undefined>();
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<AgentMemoryItem | null>(null);
  const [saving, setSaving] = useState(false);
  const [form] = Form.useForm<MemoryFormValues>();

  const fetchMemories = useCallback(
    async (signal?: AbortSignal) => {
      if (platformAdmin || !selectedStoreId) {
        setItems([]);
        setTotal(0);
        return;
      }
      setLoading(true);
      setLoadError(null);
      try {
        const res = await memoriesApi.list(
          {
            store_id: selectedStoreId,
            memory_type: typeFilter,
            status: statusFilter,
            page,
            page_size: pageSize,
          },
          signal,
        );
        setItems(res.items ?? []);
        setTotal(res.total ?? 0);
      } catch (err) {
        if (signal?.aborted) return;
        setLoadError(errorMessage(err));
      } finally {
        if (!signal?.aborted) setLoading(false);
      }
    },
    [page, pageSize, platformAdmin, selectedStoreId, statusFilter, typeFilter],
  );

  useEffect(() => {
    const controller = new AbortController();
    void fetchMemories(controller.signal);
    return () => controller.abort();
  }, [fetchMemories]);

  const openCreateModal = () => {
    setEditing(null);
    form.resetFields();
    form.setFieldsValue({ memory_type: 'STORE_PREFERENCE', confidence: 0.9 });
    setModalOpen(true);
  };

  const openEditModal = (item: AgentMemoryItem) => {
    setEditing(item);
    form.setFieldsValue({
      memory_type: item.memory_type,
      content: item.content,
      confidence: item.confidence,
      status: item.status,
    });
    setModalOpen(true);
  };

  const handleSave = async () => {
    if (!selectedStoreId) return;
    const values = await form.validateFields();
    setSaving(true);
    try {
      if (editing) {
        await memoriesApi.update(editing.memory_id, {
          content: values.content.trim(),
          confidence: values.confidence,
          status: values.status,
          version: editing.version,
        });
        void message.success('记忆已更新');
      } else {
        await memoriesApi.create({
          store_id: selectedStoreId,
          memory_type: values.memory_type,
          content: values.content.trim(),
          source_type: 'MANUAL',
          source_id: `ops:${user?.id ?? 'manual'}:${Date.now()}`,
          confidence: values.confidence,
        });
        void message.success('记忆已创建（待审核状态）');
      }
      setModalOpen(false);
      await fetchMemories();
    } catch (err) {
      void message.error(errorMessage(err));
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (memoryId: string) => {
    try {
      await memoriesApi.remove(memoryId);
      void message.success('已删除');
      await fetchMemories();
    } catch (err) {
      void message.error(errorMessage(err));
    }
  };

  const columns: ColumnsType<AgentMemoryItem> = [
    {
      title: '内容',
      dataIndex: 'content',
      key: 'content',
      render: (content: string) => (
        <Typography.Paragraph style={{ marginBottom: 0, whiteSpace: 'pre-wrap' }}>
          {content}
        </Typography.Paragraph>
      ),
    },
    {
      title: '类型',
      dataIndex: 'memory_type',
      key: 'memory_type',
      width: 110,
      render: (value: MemoryType) => <Tag>{MEMORY_TYPE_LABELS[value] ?? value}</Tag>,
    },
    {
      title: '状态',
      dataIndex: 'status',
      key: 'status',
      width: 96,
      render: (value: MemoryStatus) => (
        <Tag color={MEMORY_STATUS_COLORS[value]}>{MEMORY_STATUS_LABELS[value]}</Tag>
      ),
    },
    {
      title: '置信度',
      dataIndex: 'confidence',
      key: 'confidence',
      width: 86,
      render: (value: number) => <span className="tabular-nums">{(value * 100).toFixed(0)}%</span>,
    },
    {
      title: '更新时间',
      dataIndex: 'updated_at',
      key: 'updated_at',
      width: 170,
      render: (value?: string | null) => (
        <span className="tabular-nums" style={{ fontSize: 12, color: '#52525b' }}>
          {formatDateTime(value)}
        </span>
      ),
    },
    {
      title: '操作',
      key: 'actions',
      width: 130,
      render: (_, record) =>
        canManage ? (
          <Space size={4}>
            <Button type="link" size="small" onClick={() => openEditModal(record)}>
              编辑
            </Button>
            <Popconfirm title="确认删除该记忆？" onConfirm={() => void handleDelete(record.memory_id)}>
              <Button type="link" size="small" danger>
                删除
              </Button>
            </Popconfirm>
          </Space>
        ) : (
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>只读</Typography.Text>
        ),
    },
  ];

  if (platformAdmin) {
    return (
      <Alert
        type="warning"
        showIcon
        message="平台管理员不进入店铺长期记忆管理"
        description="长期记忆仅限店铺成员按本店作用域访问。"
      />
    );
  }

  return (
    <Space direction="vertical" size={18} style={{ width: '100%' }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={4} style={{ margin: 0, display: 'flex', alignItems: 'center', gap: 8 }}>
            <DatabaseOutlined />
            长期记忆
          </Typography.Title>
          <Typography.Text type="secondary">
            记录店铺专属偏好与历史错例复盘；Agent 在制定方案时会参考「生效中」的记忆。
          </Typography.Text>
        </div>
        {canManage && selectedStoreId ? (
          <Button type="primary" icon={<PlusOutlined />} onClick={openCreateModal}>
            新增记忆
          </Button>
        ) : null}
      </div>

      {!selectedStoreId ? (
        <Alert type="info" showIcon message="请先在顶部选择一个店铺。" />
      ) : null}

      <Card
        size="small"
        extra={
          <Space wrap>
            <Select
              allowClear
              placeholder="全部类型"
              value={typeFilter}
              onChange={(value) => {
                setTypeFilter(value);
                setPage(1);
              }}
              options={TYPE_OPTIONS}
              style={{ width: 130 }}
            />
            <Select
              allowClear
              placeholder="全部状态"
              value={statusFilter}
              onChange={(value) => {
                setStatusFilter(value);
                setPage(1);
              }}
              options={STATUS_OPTIONS}
              style={{ width: 120 }}
            />
            <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void fetchMemories()}>
              刷新
            </Button>
          </Space>
        }
      >
        {loadError ? <Alert type="error" showIcon message={loadError} style={{ marginBottom: 14 }} /> : null}
        <Table<AgentMemoryItem>
          rowKey="memory_id"
          loading={loading}
          columns={columns}
          dataSource={items}
          pagination={false}
          locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无长期记忆" /> }}
        />
        {total > 0 ? (
          <div style={{ display: 'flex', justifyContent: 'flex-end', marginTop: 14 }}>
            <Pagination
              current={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextSize) => {
                setPage(nextPage);
                setPageSize(nextSize);
              }}
            />
          </div>
        ) : null}
      </Card>

      <Modal
        title={editing ? '编辑记忆' : '新增记忆'}
        open={modalOpen}
        onCancel={() => setModalOpen(false)}
        onOk={() => void handleSave()}
        confirmLoading={saving}
        destroyOnHidden
      >
        <Form form={form} layout="vertical">
          <Form.Item name="memory_type" label="类型" rules={[{ required: true }]}>
            <Select options={TYPE_OPTIONS} disabled={Boolean(editing)} />
          </Form.Item>
          {editing ? (
            <Form.Item name="status" label="状态" rules={[{ required: true }]}>
              <Select options={STATUS_OPTIONS} />
            </Form.Item>
          ) : null}
          <Form.Item name="confidence" label="置信度 (0 ~ 1)" rules={[{ required: true }]}>
            <InputNumber min={0} max={1} step={0.05} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="content" label="记忆内容" rules={[{ required: true, message: '请输入记忆内容' }]}>
            <Input.TextArea rows={4} maxLength={4000} placeholder="例如：本店大促期间安全库存阈值至少上调至 14 天销量。" />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
}
