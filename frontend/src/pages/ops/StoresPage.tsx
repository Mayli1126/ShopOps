import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Alert,
  Button,
  Form,
  Input,
  Modal,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { ColumnsType } from 'antd/es/table';
import { EditOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { errorMessage, isApiError } from '@/api/errors';
import { storeApi, type StoreCreateRequest, type StoreUpdateRequest } from '@/api/stores';
import type { Store } from '@/api/types';
import { useAuthStore } from '@/auth/authStore';
import { StateView } from '@/components/states/StateView';
import { useIdempotentAction } from '@/hooks/useIdempotentAction';
import type { StoreRole } from '@/types';

interface StoreRow extends Store {
  role?: StoreRole;
}

interface StoreFormValues {
  name: string;
  timezone?: string;
}

function StoreFormModal({
  open,
  editing,
  pending,
  error,
  onCancel,
  onSubmit,
}: {
  open: boolean;
  editing: StoreRow | null;
  pending: boolean;
  error: unknown;
  onCancel: () => void;
  onSubmit: (values: StoreFormValues) => void;
}) {
  const [form] = Form.useForm<StoreFormValues>();

  useEffect(() => {
    if (!open) return;
    if (editing) {
      form.setFieldsValue({ name: editing.name, timezone: editing.timezone });
    } else {
      form.resetFields();
    }
  }, [editing, form, open]);

  return (
    <Modal
      open={open}
      title={editing ? '编辑店铺' : '创建店铺'}
      onCancel={onCancel}
      destroyOnClose={false}
      forceRender
      footer={
        <Space>
          <Button onClick={onCancel} disabled={pending}>
            取消
          </Button>
          <Button
            type="primary"
            loading={pending}
            disabled={pending}
            data-testid="store-submit"
            onClick={() => form.submit()}
          >
            {editing ? '保存' : '创建'}
          </Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">
        {editing
          ? '仅可修改店铺名称和时区；店铺 owner 创建后不变，不支持 owner 转让。'
          : '创建成功后你将成为该店铺的 STORE_ADMIN / owner，并自动切换到新店铺。'}
      </Typography.Paragraph>
      {error ? (
        <Alert
          type="error"
          showIcon
          data-testid="store-form-error"
          message="操作失败"
          description={errorMessage(error)}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      <Form<StoreFormValues> form={form} layout="vertical" onFinish={onSubmit} disabled={pending}>
        <Form.Item
          label="店铺名称"
          name="name"
          rules={[
            { required: true, message: '请输入店铺名称' },
            { whitespace: true, message: '店铺名称不能只有空格' },
          ]}
        >
          <Input placeholder="请输入店铺名称" />
        </Form.Item>
        <Form.Item label="时区（可选）" name="timezone">
          <Input placeholder="留空由后端使用默认时区" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

export function StoresPage() {
  const authUser = useAuthStore((state) => state.user);
  const refreshMe = useAuthStore((state) => state.refreshMe);
  const selectStore = useAuthStore((state) => state.selectStore);
  const [rows, setRows] = useState<StoreRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<StoreRow | null>(null);

  const createPayload = useRef<StoreCreateRequest | null>(null);
  const updatePayload = useRef<{ storeId: string; body: StoreUpdateRequest } | null>(null);

  const createAction = useIdempotentAction('stores:create', async (idempotencyKey) => {
    if (!createPayload.current) throw new Error('missing create payload');
    return storeApi.create(createPayload.current, idempotencyKey);
  });
  const updateAction = useIdempotentAction(`stores:update:${editing?.id ?? 'none'}`, async (key) => {
    if (!updatePayload.current) throw new Error('missing update payload');
    return storeApi.update(updatePayload.current.storeId, updatePayload.current.body, key);
  });

  const load = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const [page, me] = await Promise.all([
        storeApi.list({ page: 1, page_size: 100 }),
        refreshMe(),
      ]);
      const roleByStore = new Map<string, StoreRole>();
      for (const store of me.stores ?? []) {
        if (store.role) roleByStore.set(store.store_id, store.role);
      }
      setRows(page.items.map((store) => ({ ...store, role: roleByStore.get(store.id) })));
    } catch (error) {
      setLoadError(error);
    } finally {
      setLoading(false);
    }
  }, [refreshMe]);

  const platformAdmin = authUser?.platform_role === 'PLATFORM_ADMIN';

  useEffect(() => {
    if (!platformAdmin) void load();
  }, [load, platformAdmin]);

  if (platformAdmin) {
    return (
      <StateView
        kind="forbidden"
        title="平台管理员不进入店铺管理"
        description="店铺创建/编辑属于店铺业务操作，仅店铺负责人 STORE_ADMIN 或店铺创建者可操作；平台管理员不能代替店铺执行业务写操作。"
      />
    );
  }

  const openCreate = () => {
    setEditing(null);
    createAction.reset();
    updateAction.reset();
    setModalOpen(true);
  };

  const openEdit = (row: StoreRow) => {
    setEditing(row);
    createAction.reset();
    updateAction.reset();
    setModalOpen(true);
  };

  const handleSubmit = async (values: StoreFormValues) => {
    setSuccess(null);
    if (editing) {
      updatePayload.current = {
        storeId: editing.id,
        body: {
          name: values.name.trim(),
          ...(values.timezone?.trim() ? { timezone: values.timezone.trim() } : {}),
        },
      };
      const result = await updateAction.run();
      if (result) {
        setModalOpen(false);
        setEditing(null);
        setSuccess('店铺已更新');
        await refreshMe();
        await load();
      }
      return;
    }

    createPayload.current = {
      name: values.name.trim(),
      ...(values.timezone?.trim() ? { timezone: values.timezone.trim() } : {}),
    };
    const result = await createAction.run();
    if (result) {
      setModalOpen(false);
      setSuccess('店铺已创建，已切换到新店铺');
      await refreshMe();
      selectStore(result.id);
      await load();
    }
  };

  if (loading && rows.length === 0) {
    return <StateView kind="loading" description="正在加载店铺列表…" />;
  }
  if (loadError && rows.length === 0) {
    return (
      <StateView
        kind="error"
        title="店铺列表加载失败"
        error={isApiError(loadError) ? loadError : null}
        description={errorMessage(loadError)}
        onRetry={() => void load()}
      />
    );
  }

  const columns: ColumnsType<StoreRow> = [
    {
      title: '店铺名称',
      dataIndex: 'name',
      key: 'name',
      render: (name: string, row) => (
        <Space direction="vertical" size={0}>
          <Typography.Text strong>{name}</Typography.Text>
          <Typography.Text type="secondary" copyable={{ text: row.id }}>
            {row.id}
          </Typography.Text>
        </Space>
      ),
    },
    { title: '时区', dataIndex: 'timezone', key: 'timezone' },
    {
      title: '类型',
      dataIndex: 'store_type',
      key: 'store_type',
      render: (value: string) => <Tag>{value}</Tag>,
    },
    { title: '状态', dataIndex: 'status', key: 'status', render: (value: string) => <Tag>{value}</Tag> },
    {
      title: '我的角色',
      dataIndex: 'role',
      key: 'role',
      render: (role: StoreRole | undefined) =>
        role ? <Tag color="blue">{role}</Tag> : <Tag color="red">未知角色</Tag>,
    },
    {
      title: '操作',
      key: 'actions',
      render: (_: unknown, row) =>
        row.role === 'STORE_ADMIN' ? (
          <Button
            size="small"
            icon={<EditOutlined />}
            data-testid={`edit-store-${row.id}`}
            onClick={() => openEdit(row)}
          >
            编辑
          </Button>
        ) : (
          <Typography.Text type="secondary">只读</Typography.Text>
        ),
    },
  ];

  const modalError = editing ? updateAction.error : createAction.error;
  const modalPending = editing ? updateAction.pending : createAction.pending;

  return (
    <div data-testid="stores-page">
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 16, flexWrap: 'wrap' }}>
          <div>
            <Typography.Title level={2}>店铺管理</Typography.Title>
            <Typography.Paragraph type="secondary">
              管理当前账号加入的店铺。创建店铺后会刷新 /api/auth/me 并自动选中新店铺；仅店铺负责人可编辑店铺信息。
            </Typography.Paragraph>
          </div>
          <Space>
            <Button icon={<ReloadOutlined />} onClick={() => void load()} loading={loading}>
              刷新
            </Button>
            <Button
              type="primary"
              icon={<PlusOutlined />}
              data-testid="create-store"
              onClick={openCreate}
            >
              创建店铺
            </Button>
          </Space>
        </div>

        {success ? <Alert type="success" showIcon message={success} data-testid="stores-success" /> : null}
        {loadError ? (
          <Alert
            type="error"
            showIcon
            message="列表刷新失败"
            description={errorMessage(loadError)}
            data-testid="stores-load-error"
          />
        ) : null}

        {rows.length === 0 ? (
          <StateView
            kind="empty"
            title="还没有可管理的店铺"
            description="创建一家店铺并成为 STORE_ADMIN / owner；创建后会自动切换到新店铺。"
            action={
              <Button type="primary" data-testid="empty-create-store" onClick={openCreate}>
                创建店铺
              </Button>
            }
          />
        ) : (
          <Table<StoreRow>
            rowKey="id"
            columns={columns}
            dataSource={rows}
            loading={loading}
            pagination={false}
            scroll={{ x: 900 }}
          />
        )}
      </Space>

      <StoreFormModal
        open={modalOpen}
        editing={editing}
        pending={modalPending}
        error={modalError}
        onCancel={() => {
          if (modalPending) return;
          setModalOpen(false);
          setEditing(null);
        }}
        onSubmit={(values) => void handleSubmit(values)}
      />
    </div>
  );
}
