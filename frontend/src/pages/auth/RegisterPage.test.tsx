import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { RegisterPage } from './RegisterPage';

function renderRegister() {
  return render(
    <MemoryRouter
      initialEntries={['/register']}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/register" element={<RegisterPage />} />
        <Route path="/login" element={<div data-testid="login-route">login-route</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function fillRegisterForm(password = 'password-1', confirmPassword = 'password-1') {
  fireEvent.change(screen.getByPlaceholderText('请输入用户名'), { target: { value: 'new-user' } });
  fireEvent.change(screen.getByPlaceholderText('请输入密码'), { target: { value: password } });
  fireEvent.change(screen.getByPlaceholderText('请再次输入密码'), {
    target: { value: confirmPassword },
  });
}

describe('RegisterPage', () => {
  const register = vi.fn();

  beforeEach(() => {
    resetAuthStoreForTests();
    register.mockReset();
    useAuthStore.setState({ status: 'anonymous', register });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('validates required fields and password confirmation', async () => {
    renderRegister();
    fillRegisterForm('password-1', 'password-2');
    fireEvent.click(screen.getByRole('button', { name: /注\s*册/ }));
    expect(await screen.findByText('两次输入的密码不一致', {}, { timeout: 10000 })).toBeInTheDocument();
    expect(register).not.toHaveBeenCalled();
  });

  it('shows API error message on failure', async () => {
    register.mockRejectedValueOnce(new ApiError({ code: 'RATE_LIMITED', httpStatus: 429 }));
    renderRegister();
    fillRegisterForm();
    fireEvent.click(screen.getByRole('button', { name: /注\s*册/ }));
    expect(await screen.findByTestId('register-error', {}, { timeout: 10000 })).toHaveTextContent('请求过于频繁');
  });

  it('shows success state and goes to login without auto-login', async () => {
    register.mockResolvedValueOnce({
      user: { id: 'u-new', username: 'new-user' },
      stores: [],
    });
    renderRegister();
    fillRegisterForm();
    fireEvent.click(screen.getByRole('button', { name: /注\s*册/ }));
    expect(await screen.findByText('注册成功', {}, { timeout: 10000 })).toBeInTheDocument();
    expect(useAuthStore.getState().status).toBe('anonymous');
    fireEvent.click(screen.getByTestId('go-login'));
    expect(await screen.findByTestId('login-route', {}, { timeout: 10000 })).toBeInTheDocument();
  });
});
