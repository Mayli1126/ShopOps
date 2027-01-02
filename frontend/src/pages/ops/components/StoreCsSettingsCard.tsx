import { useCallback, useEffect, useState } from 'react';
import { RobotOutlined, SaveOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Form,
  Input,
  Radio,
  Space,
  Switch,
  Typography,
} from 'antd';
import { errorMessage } from '@/api/errors';
import { mallAssistantApi, type StoreCsTone } from '@/api/mallAssistant';

interface StoreCsSettingsCardProps {
  storeId: string;
  canManage: boolean;
}

interface FormValues {
  ai_enabled: boolean;
  welcome_message: string;
  quick_questions_text: string;
  tone: StoreCsTone;
  handoff_message: string;
}

export function StoreCsSettingsCard({ storeId, canManage }: StoreCsSettingsCardProps) {
  const [form] = Form.useForm<FormValues>();
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const loadSettings = useCallback(() => {
    if (!storeId) return;
    setLoading(true);
    setError(null);
    mallAssistantApi
      .getStoreSettings(storeId)
      .then((data) => {
        form.setFieldsValue({
          ai_enabled: data.ai_enabled,
          welcome_message: data.welcome_message,
          quick_questions_text: (data.quick_questions ?? []).join('\n'),
          tone: data.tone,
          handoff_message: data.handoff_message,
        });
        setLoading(false);
      })
      .catch((caught) => {
        setError(errorMessage(caught));
        setLoading(false);
      });
  }, [form, storeId]);

  useEffect(() => {
    loadSettings();
  }, [loadSettings]);

  const handleSave = async (values: FormValues) => {
    if (!canManage || saving) return;
    setSaving(true);
    setNotice(null);
    setError(null);
    try {
      const quickQuestions = (values.quick_questions_text ?? '')
        .split('\n')
        .map((line) => line.trim())
        .filter(Boolean)
        .slice(0, 6);
      await mallAssistantApi.updateStoreSettings({
        store_id: storeId,
        ai_enabled: values.ai_enabled,
        welcome_message: values.welcome_message.trim(),
        quick_questions: quickQuestions,
        tone: values.tone,
        handoff_message: values.handoff_message.trim(),
      });
      setNotice('本店客服助手设置已保存，立即对消费者生效。');
    } catch (caught) {
      setError(errorMessage(caught));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card
      size="small"
      loading={loading}
      title={
        <Space size={8}>
          <RobotOutlined />
          <span>本店 AI 客服助手设置</span>
        </Space>
      }
      extra={
        canManage ? (
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            STORE_ADMIN / OPS 可配置
          </Typography.Text>
        ) : (
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            只读
          </Typography.Text>
        )
      }
      data-testid="store-cs-settings-card"
    >
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Alert
          type="info"
          showIcon
          message="安全说明"
          description="底层防注入、禁越权、禁承诺免单/赔付规则由平台统一锁定，不可修改。本店仅配置开关、欢迎语、快捷问题、语气与转人工话术；答复依据仅检索平台通用规则 + 本店专属知识库。"
        />
        {notice ? <Alert type="success" showIcon message={notice} closable onClose={() => setNotice(null)} /> : null}
        {error ? <Alert type="error" showIcon message={error} /> : null}

        <Form<FormValues>
          form={form}
          layout="vertical"
          disabled={!canManage || saving}
          onFinish={(values) => void handleSave(values)}
        >
          <Form.Item
            label="开启 AI 客服自动接待"
            name="ai_enabled"
            valuePropName="checked"
            extra="关闭后，买家在商品详情/订单页点击「联系客服」将直接创建人工工单进入对话。"
          >
            <Switch />
          </Form.Item>
          <Form.Item
            label="欢迎语"
            name="welcome_message"
            rules={[{ required: true, message: '请输入欢迎语' }, { max: 500 }]}
          >
            <Input.TextArea rows={2} maxLength={500} showCount />
          </Form.Item>
          <Form.Item
            label="快捷问题（每行一条，最多 6 条）"
            name="quick_questions_text"
          >
            <Input.TextArea
              rows={3}
              placeholder={'这件商品有货吗？有哪些规格？\n发货和退换货规则是什么？'}
            />
          </Form.Item>
          <Form.Item label="回复语气风格" name="tone">
            <Radio.Group optionType="button">
              <Radio.Button value="FRIENDLY">亲切友好</Radio.Button>
              <Radio.Button value="CONCISE">简洁高效</Radio.Button>
              <Radio.Button value="PROFESSIONAL">专业严谨</Radio.Button>
            </Radio.Group>
          </Form.Item>
          <Form.Item
            label="转人工提示话术"
            name="handoff_message"
            rules={[{ required: true, message: '请输入转人工话术' }, { max: 500 }]}
          >
            <Input.TextArea rows={2} maxLength={500} showCount />
          </Form.Item>
          {canManage ? (
            <Button type="primary" htmlType="submit" icon={<SaveOutlined />} loading={saving}>
              保存客服助手设置
            </Button>
          ) : null}
        </Form>
      </Space>
    </Card>
  );
}
