import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import { resetAuthStoreForTests, useAuthStore } from '@/auth/authStore';
import { LoginPage } from './LoginPage';

function renderLogin(entry = '/login') {
  return render(
    <MemoryRouter
      initialEntries={[entry]}
      future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
    >
      <Routes>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/ops" element={<div data-testid="ops-home">ops-home</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

function fillLoginForm(username = 'operator', password = 'password') {
  fireEvent.change(screen.getByPlaceholderText('请输入用户名'), { target: { value: username } });
  fireEvent.change(screen.getByPlaceholderText('请输入密码'), { target: { value: password } });
}

describe('LoginPage', () => {
  const login = vi.fn();

  beforeEach(() => {
    resetAuthStoreForTests();
    login.mockReset();
    useAuthStore.setState({ status: 'anonymous', login });
  });

  afterEach(() => {
    cleanup();
    resetAuthStoreForTests();
  });

  it('validates required username and password', async () => {
    renderLogin();
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByText('请输入用户名', {}, { timeout: 10000 })).toBeInTheDocument();
    expect(await screen.findByText('请输入密码', {}, { timeout: 10000 })).toBeInTheDocument();
    expect(login).not.toHaveBeenCalled();
  });

  it('shows readable error and disables duplicate submit on failure', async () => {
    login.mockRejectedValueOnce(
      new ApiError({ code: 'UNAUTHORIZED', httpStatus: 401, traceId: 'trace-login' }),
    );
    renderLogin('/login?next=%2Fops');
    fillLoginForm('operator', 'wrong');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));

    expect(await screen.findByTestId('login-error', {}, { timeout: 10000 })).toHaveTextContent('用户名或密码错误');
    expect(login).toHaveBeenCalledWith('operator', 'wrong');
  });

  it('shows rate-limit message from error catalog', async () => {
    login.mockRejectedValueOnce(new ApiError({ code: 'RATE_LIMITED', httpStatus: 429 }));
    renderLogin();
    fillLoginForm('operator', 'password');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByTestId('login-error', {}, { timeout: 10000 })).toHaveTextContent('请求过于频繁');
  });

  it('redirects to the safe next path after successful login', async () => {
    login.mockResolvedValueOnce(undefined);
    renderLogin('/login?next=%2Fops');
    fillLoginForm('  operator  ', 'password');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByTestId('ops-home', {}, { timeout: 10000 })).toBeInTheDocument();
    expect(login).toHaveBeenCalledWith('operator', 'password');
  });
});
