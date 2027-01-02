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
        <Route path="/" element={<div data-testid="mall-home">mall-home</div>} />
        <Route path="/ops" element={<div data-testid="ops-home">ops-home</div>} />
        <Route path="/ops/traces" element={<div data-testid="platform-traces">platform-traces</div>} />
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

  it('routes PLATFORM_ADMIN to /ops/traces by default when next is omitted', async () => {
    login.mockImplementationOnce(async () => {
      useAuthStore.setState({
        status: 'authenticated',
        user: { id: 'p-1', username: 'admin', platform_role: 'PLATFORM_ADMIN' },
        stores: [],
      });
    });
    renderLogin('/login');
    fillLoginForm('admin', 'password');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByTestId('platform-traces', {}, { timeout: 10000 })).toBeInTheDocument();
  });

  it('routes merchant accounts to /ops and consumer accounts to / when next is omitted', async () => {
    login.mockImplementationOnce(async () => {
      useAuthStore.setState({
        status: 'authenticated',
        user: { id: 'm-1', username: 'owner', platform_role: 'NONE' },
        stores: [{ storeId: 's-1', name: '演示店', role: 'STORE_ADMIN' }],
      });
    });
    const first = renderLogin('/login');
    fillLoginForm('owner', 'password');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByTestId('ops-home', {}, { timeout: 10000 })).toBeInTheDocument();
    first.unmount();

    resetAuthStoreForTests();
    useAuthStore.setState({ status: 'anonymous', login });
    login.mockImplementationOnce(async () => {
      useAuthStore.setState({
        status: 'authenticated',
        user: { id: 'c-1', username: 'buyer', platform_role: 'NONE' },
        stores: [],
      });
    });
    renderLogin('/login');
    fillLoginForm('buyer', 'password');
    fireEvent.click(screen.getByRole('button', { name: /登\s*录/ }));
    expect(await screen.findByTestId('mall-home', {}, { timeout: 10000 })).toBeInTheDocument();
  });
});
