import { useState } from 'react';
import { Alert, Button, Form, Input, Result, Typography } from 'antd';
import { LockOutlined, UserOutlined } from '@ant-design/icons';
import { Link, useNavigate } from 'react-router-dom';
import { isApiError, type ApiError } from '@/api/errors';
import { useAuthStore } from '@/auth/authStore';

interface RegisterFormValues {
  username: string;
  password: string;
  confirmPassword: string;
  nickname?: string;
}

export function RegisterPage() {
  const register = useAuthStore((state) => state.register);
  const navigate = useNavigate();
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);
  const [registeredUsername, setRegisteredUsername] = useState<string | null>(null);

  const handleFinish = async (values: RegisterFormValues) => {
    setSubmitting(true);
    setError(null);
    try {
      await register({
        username: values.username.trim(),
        password: values.password,
        nickname: values.nickname?.trim() || undefined,
      });
      setRegisteredUsername(values.username.trim());
    } catch (caught) {
      if (isApiError(caught)) setError(caught);
    } finally {
      setSubmitting(false);
    }
  };

  if (registeredUsername) {
    return (
      <Result
        status="success"
        title="注册成功"
        subTitle="注册接口仅返回用户信息，不返回令牌；请前往登录页登录。"
        extra={
          <Button
            type="primary"
            data-testid="go-login"
            onClick={() => navigate(`/login?username=${encodeURIComponent(registeredUsername)}`)}
          >
            前往登录
          </Button>
        }
      />
    );
  }

  return (
    <div>
      <Typography.Title level={3}>注册</Typography.Title>
      <Typography.Paragraph type="secondary">
        注册消费者账号；注册成功后请前往登录页登录，不会自动创建登录会话。
      </Typography.Paragraph>
      {error ? (
        <Alert
          type="error"
          showIcon
          data-testid="register-error"
          message="注册失败"
          description={error.userMessage}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      <Form<RegisterFormValues>
        layout="vertical"
        onFinish={handleFinish}
        disabled={submitting}
        requiredMark={false}
      >
        <Form.Item
          label="用户名"
          name="username"
          rules={[
            { required: true, message: '请输入用户名' },
            { whitespace: true, message: '用户名不能只有空格' },
            { max: 64, message: '用户名不超过 64 个字符' },
          ]}
        >
          <Input prefix={<UserOutlined />} autoComplete="username" placeholder="请输入用户名" />
        </Form.Item>
        <Form.Item label="昵称（可选）" name="nickname">
          <Input placeholder="请输入昵称" />
        </Form.Item>
        <Form.Item
          label="密码"
          name="password"
          rules={[{ required: true, message: '请输入密码' }]}
        >
          <Input.Password prefix={<LockOutlined />} autoComplete="new-password" placeholder="请输入密码" />
        </Form.Item>
        <Form.Item
          label="确认密码"
          name="confirmPassword"
          dependencies={['password']}
          rules={[
            { required: true, message: '请再次输入密码' },
            ({ getFieldValue }) => ({
              validator(_, value) {
                if (!value || getFieldValue('password') === value) return Promise.resolve();
                return Promise.reject(new Error('两次输入的密码不一致'));
              },
            }),
          ]}
        >
          <Input.Password prefix={<LockOutlined />} autoComplete="new-password" placeholder="请再次输入密码" />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={submitting} disabled={submitting} block>
            注册
          </Button>
        </Form.Item>
      </Form>
      <Typography.Text type="secondary">
        已有账号？<Link to="/login">去登录</Link>
      </Typography.Text>
    </div>
  );
}
