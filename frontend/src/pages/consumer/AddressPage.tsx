import { useEffect, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Modal,
  Popconfirm,
  Space,
  Switch,
  Tag,
  Typography,
} from 'antd';
import { consumerApi, type AddressInput } from '@/api/consumer';
import { errorMessage } from '@/api/errors';
import type { Address } from '@/api/types';
import { StateView } from '@/components/states/StateView';
import { usePageTitle } from '@/pages/mall/usePageTitle';
import { formatAddress, isValidPhone } from './consumerUtils';
import { useConsumerResource } from './useConsumerResource';

interface AddressFormValues {
  recipient: string;
  phone: string;
  province: string;
  city: string;
  district?: string;
  detail: string;
  is_default?: boolean;
}

function AddressFormModal({
  open,
  editing,
  pending,
  error,
  onCancel,
  onSubmit,
}: {
  open: boolean;
  editing: Address | null;
  pending: boolean;
  error: unknown;
  onCancel: () => void;
  onSubmit: (values: AddressFormValues) => void;
}) {
  const [form] = Form.useForm<AddressFormValues>();

  useEffect(() => {
    if (!open) return;
    if (editing) {
      form.setFieldsValue({
        recipient: editing.recipient,
        phone: editing.phone,
        province: editing.province,
        city: editing.city,
        district: editing.district ?? '',
        detail: editing.detail,
        is_default: Boolean(editing.is_default),
      });
    } else {
      form.resetFields();
      form.setFieldsValue({ is_default: false });
    }
  }, [editing, form, open]);

  return (
    <Modal
      open={open}
      title={editing ? '编辑收货地址' : '新增收货地址'}
      onCancel={onCancel}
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
            data-testid="address-submit"
            onClick={() => form.submit()}
          >
            保存
          </Button>
        </Space>
      }
    >
      {error ? (
        <Alert
          type="error"
          showIcon
          data-testid="address-form-error"
          message="保存地址失败"
          description={errorMessage(error)}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      <Form<AddressFormValues>
        form={form}
        layout="vertical"
        onFinish={onSubmit}
        disabled={pending}
      >
        <Form.Item
          label="收货人"
          name="recipient"
          rules={[
            { required: true, message: '请输入收货人' },
            { whitespace: true, message: '收货人不能只有空格' },
          ]}
        >
          <Input placeholder="请输入收货人" />
        </Form.Item>
        <Form.Item
          label="手机号"
          name="phone"
          rules={[
            { required: true, message: '请输入手机号' },
            {
              validator(_, value: string | undefined) {
                if (!value || !value.trim()) return Promise.resolve();
                return isValidPhone(value)
                  ? Promise.resolve()
                  : Promise.reject(new Error('请输入正确的 11 位手机号'));
              },
            },
          ]}
        >
          <Input placeholder="请输入 11 位手机号" />
        </Form.Item>
        <Form.Item
          label="省份"
          name="province"
          rules={[{ required: true, message: '请输入省份' }, { whitespace: true, message: '省份不能为空' }]}
        >
          <Input placeholder="请输入省份" />
        </Form.Item>
        <Form.Item
          label="城市"
          name="city"
          rules={[{ required: true, message: '请输入城市' }, { whitespace: true, message: '城市不能为空' }]}
        >
          <Input placeholder="请输入城市" />
        </Form.Item>
        <Form.Item label="区县（可选）" name="district">
          <Input placeholder="请输入区县" />
        </Form.Item>
        <Form.Item
          label="详细地址"
          name="detail"
          rules={[{ required: true, message: '请输入详细地址' }, { whitespace: true, message: '详细地址不能为空' }]}
        >
          <Input.TextArea placeholder="请输入街道、门牌号等详细地址" rows={3} />
        </Form.Item>
        <Form.Item label="设为默认地址" name="is_default" valuePropName="checked">
          <Switch aria-label="设为默认地址" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

export function AddressPage() {
  usePageTitle('收货地址 - ShopOps 商城', '管理本人收货地址并设置默认地址。');
  const resource = useConsumerResource('addresses', (signal) =>
    consumerApi.listAddresses({ page: 1, page_size: 100 }, { signal }),
  );
  const [modalOpen, setModalOpen] = useState(false);
  const [editing, setEditing] = useState<Address | null>(null);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<unknown>(null);
  const [pendingId, setPendingId] = useState<string | null>(null);
  const [actionError, setActionError] = useState<unknown>(null);
  const [success, setSuccess] = useState<string | null>(null);

  const openCreate = () => {
    setEditing(null);
    setSaveError(null);
    setModalOpen(true);
  };

  const openEdit = (address: Address) => {
    setEditing(address);
    setSaveError(null);
    setModalOpen(true);
  };

  const handleSubmit = async (values: AddressFormValues) => {
    if (saving) return;
    setSaving(true);
    setSaveError(null);
    const payload: AddressInput = {
      recipient: values.recipient.trim(),
      phone: values.phone.trim(),
      province: values.province.trim(),
      city: values.city.trim(),
      ...(values.district?.trim()
        ? { district: values.district.trim() }
        : editing
          ? { district: '' }
          : {}),
      detail: values.detail.trim(),
      is_default: Boolean(values.is_default),
    };
    try {
      if (editing) {
        await consumerApi.updateAddress(editing.id, payload);
        setSuccess('地址已更新');
      } else {
        await consumerApi.createAddress(payload);
        setSuccess('地址已新增');
      }
      setModalOpen(false);
      setEditing(null);
      resource.retry();
    } catch (caught) {
      setSaveError(caught);
    } finally {
      setSaving(false);
    }
  };

  const setDefault = async (address: Address) => {
    if (pendingId) return;
    setPendingId(address.id);
    setActionError(null);
    setSuccess(null);
    try {
      await consumerApi.setDefaultAddress(address.id);
      setSuccess('已设为默认地址');
      resource.retry();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingId(null);
    }
  };

  const removeAddress = async (address: Address) => {
    if (pendingId) return;
    setPendingId(address.id);
    setActionError(null);
    setSuccess(null);
    try {
      await consumerApi.deleteAddress(address.id);
      setSuccess('地址已删除');
      resource.retry();
    } catch (caught) {
      setActionError(caught);
    } finally {
      setPendingId(null);
    }
  };

  if (resource.loading && !resource.data) {
    return <StateView kind="loading" description="正在加载收货地址…" />;
  }

  if (resource.error && !resource.data) {
    return (
      <StateView
        kind="error"
        title="收货地址加载失败"
        description={errorMessage(resource.error)}
        error={resource.error instanceof Error ? resource.error : null}
        onRetry={resource.retry}
      />
    );
  }

  const addresses = resource.data?.items ?? [];

  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }} data-testid="address-page">
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
        <div>
          <Typography.Title level={2}>收货地址</Typography.Title>
          <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
            仅展示和操作当前登录用户本人的地址。
          </Typography.Paragraph>
        </div>
        <Button type="primary" data-testid="add-address" onClick={openCreate}>
          新增地址
        </Button>
      </div>

      {success ? (
        <Alert type="success" showIcon message={success} data-testid="address-success" />
      ) : null}
      {actionError ? (
        <Alert
          type="error"
          showIcon
          message="地址操作失败"
          description={errorMessage(actionError)}
          data-testid="address-action-error"
        />
      ) : null}

      {addresses.length === 0 ? (
        <StateView
          kind="empty"
          title="暂无收货地址"
          description="新增收货地址后即可在结算时选择。"
          action={
            <Button type="primary" onClick={openCreate}>
              新增地址
            </Button>
          }
        />
      ) : (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {addresses.map((address) => (
            <Card key={address.id} size="small" data-testid={`address-card-${address.id}`}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
                <Space direction="vertical" size="small">
                  <Space wrap>
                    <Typography.Text strong>{address.recipient}</Typography.Text>
                    <Typography.Text>{address.phone}</Typography.Text>
                    {address.is_default ? <Tag color="blue">默认</Tag> : null}
                  </Space>
                  <Typography.Text>{formatAddress(address)}</Typography.Text>
                </Space>
                <Space wrap>
                  <Button size="small" onClick={() => openEdit(address)} disabled={pendingId !== null}>
                    编辑
                  </Button>
                  <Button
                    size="small"
                    disabled={Boolean(address.is_default) || pendingId !== null}
                    onClick={() => void setDefault(address)}
                  >
                    设为默认
                  </Button>
                  <Popconfirm
                    title="确认删除该地址？"
                    okText="确认删除"
                    cancelText="取消"
                    disabled={pendingId !== null}
                    onConfirm={() => removeAddress(address)}
                  >
                    <Button size="small" danger disabled={pendingId !== null}>
                      删除
                    </Button>
                  </Popconfirm>
                </Space>
              </div>
            </Card>
          ))}
        </Space>
      )}

      <AddressFormModal
        open={modalOpen}
        editing={editing}
        pending={saving}
        error={saveError}
        onCancel={() => {
          if (saving) return;
          setModalOpen(false);
        }}
        onSubmit={(values) => void handleSubmit(values)}
      />
    </Space>
  );
}
