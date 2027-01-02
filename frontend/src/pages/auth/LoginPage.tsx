import { useState } from 'react';
import { Alert, Button, Form, Input, Typography } from 'antd';
import { LockOutlined, UserOutlined } from '@ant-design/icons';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { isApiError, type ApiError } from '@/api/errors';
import { useAuthStore } from '@/auth/authStore';
import { safeNextPath } from '@/components/guards/RequireAuth';

interface LoginFormValues {
  username: string;
  password: string;
}

function loginErrorMessage(error: ApiError): string {
  if (error.code === 'UNAUTHORIZED') return '用户名或密码错误，请检查后重试';
  return error.userMessage;
}

export function LoginPage() {
  const login = useAuthStore((state) => state.login);
  const logoutWarning = useAuthStore((state) => state.logoutWarning);
  const navigate = useNavigate();
  const location = useLocation();
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<ApiError | null>(null);
  const params = new URLSearchParams(location.search);
  const next = safeNextPath(params.get('next'));
  const initialUsername = params.get('username') ?? '';

  const handleFinish = async (values: LoginFormValues) => {
    setSubmitting(true);
    setError(null);
    try {
      await login(values.username.trim(), values.password);
      const rawNext = params.get('next');
      const hasExplicitNext = Boolean(rawNext && rawNext.startsWith('/') && !rawNext.startsWith('//'));
      if (hasExplicitNext) {
        navigate(next, { replace: true });
      } else {
        const authState = useAuthStore.getState();
        if (authState.user?.platform_role === 'PLATFORM_ADMIN') {
          navigate('/ops/traces', { replace: true });
        } else if (authState.stores.length > 0) {
          navigate('/ops', { replace: true });
        } else {
          navigate('/', { replace: true });
        }
      }
    } catch (caught) {
      if (isApiError(caught)) {
        setError(caught);
      } else {
        setError(null);
      }
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div>
      <Typography.Title level={3}>登录</Typography.Title>
      <Typography.Paragraph type="secondary">
        使用 ShopOps 账号登录；访问令牌仅保存在内存，刷新会话由 HttpOnly Cookie 管理。
      </Typography.Paragraph>
      {logoutWarning ? (
        <Alert
          type="warning"
          showIcon
          data-testid="logout-warning"
          message="退出提示"
          description={logoutWarning}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      {error ? (
        <Alert
          type="error"
          showIcon
          data-testid="login-error"
          message="登录失败"
          description={loginErrorMessage(error)}
          style={{ marginBottom: 16 }}
        />
      ) : null}
      <Form<LoginFormValues>
        layout="vertical"
        initialValues={{ username: initialUsername }}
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
          ]}
        >
          <Input prefix={<UserOutlined />} autoComplete="username" placeholder="请输入用户名" />
        </Form.Item>
        <Form.Item
          label="密码"
          name="password"
          rules={[{ required: true, message: '请输入密码' }]}
        >
          <Input.Password prefix={<LockOutlined />} autoComplete="current-password" placeholder="请输入密码" />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={submitting} disabled={submitting} block>
            登录
          </Button>
        </Form.Item>
      </Form>
      <Typography.Text type="secondary">
        还没有账号？<Link to="/register">去注册</Link>
      </Typography.Text>
    </div>
  );
}
