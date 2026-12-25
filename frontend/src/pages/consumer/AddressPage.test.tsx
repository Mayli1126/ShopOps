import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Address } from '@/api/types';
import { AddressPage } from './AddressPage';

vi.mock('@/api/consumer', () => ({
  consumerApi: {
    listAddresses: vi.fn(),
    createAddress: vi.fn(),
    updateAddress: vi.fn(),
    deleteAddress: vi.fn(),
    setDefaultAddress: vi.fn(),
  },
}));

import { consumerApi } from '@/api/consumer';

const consumerMock = vi.mocked(consumerApi);

const address: Address = {
  id: 'addr-1',
  user_id: 'u-1',
  recipient: '张三',
  phone: '13800138000',
  province: '浙江省',
  city: '杭州市',
  district: '西湖区',
  detail: '文三路 1 号',
  is_default: true,
};

const secondAddress: Address = {
  ...address,
  id: 'addr-2',
  recipient: '李四',
  phone: '13900139000',
  detail: '滨江区 2 号',
  is_default: false,
};

function renderPage() {
  return render(
    <MemoryRouter future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
      <AddressPage />
    </MemoryRouter>,
  );
}

function fillForm(values: {
  recipient: string;
  phone: string;
  province: string;
  city: string;
  district?: string;
  detail: string;
}) {
  fireEvent.change(screen.getByPlaceholderText('请输入收货人'), { target: { value: values.recipient } });
  fireEvent.change(screen.getByPlaceholderText('请输入 11 位手机号'), { target: { value: values.phone } });
  fireEvent.change(screen.getByPlaceholderText('请输入省份'), { target: { value: values.province } });
  fireEvent.change(screen.getByPlaceholderText('请输入城市'), { target: { value: values.city } });
  if (values.district) {
    fireEvent.change(screen.getByPlaceholderText('请输入区县'), { target: { value: values.district } });
  }
  fireEvent.change(screen.getByPlaceholderText('请输入街道、门牌号等详细地址'), {
    target: { value: values.detail },
  });
}

describe('AddressPage', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    consumerMock.listAddresses.mockResolvedValue({
      items: [address, secondAddress],
      total: 2,
      page: 1,
      page_size: 100,
    });
    consumerMock.createAddress.mockResolvedValue(secondAddress);
    consumerMock.updateAddress.mockResolvedValue(address);
    consumerMock.setDefaultAddress.mockResolvedValue(secondAddress);
    consumerMock.deleteAddress.mockResolvedValue({ id: 'addr-2', status: 'ACCEPTED' });
  });

  afterEach(() => cleanup());

  it('lists own addresses, sets default and deletes with confirmation', async () => {
    renderPage();
    expect(await screen.findByTestId('address-card-addr-1')).toBeInTheDocument();
    expect(screen.getByText('默认')).toBeInTheDocument();
    expect(screen.getByText('浙江省 杭州市 西湖区 文三路 1 号')).toBeInTheDocument();

    const secondCard = screen.getByTestId('address-card-addr-2');
    fireEvent.click(within(secondCard).getByRole('button', { name: '设为默认' }));
    await waitFor(() => expect(consumerMock.setDefaultAddress).toHaveBeenCalledWith('addr-2'));
    await waitFor(() => expect(consumerMock.listAddresses).toHaveBeenCalledTimes(2));

    fireEvent.click(within(screen.getByTestId('address-card-addr-2')).getByRole('button', { name: /删\s*除/ }));
    fireEvent.click(await screen.findByRole('button', { name: '确认删除' }));
    await waitFor(() => expect(consumerMock.deleteAddress).toHaveBeenCalledWith('addr-2'));
    expect(await screen.findByTestId('address-success')).toHaveTextContent('地址已删除');
  });

  it('validates phone and required fields before creating an address', async () => {
    renderPage();
    await screen.findByTestId('address-card-addr-1');
    fireEvent.click(screen.getByTestId('add-address'));

    fillForm({
      recipient: '王五',
      phone: '12345',
      province: '江苏省',
      city: '南京市',
      detail: '中山路 3 号',
    });
    fireEvent.click(screen.getByTestId('address-submit'));
    expect(await screen.findByText('请输入正确的 11 位手机号')).toBeInTheDocument();
    expect(consumerMock.createAddress).not.toHaveBeenCalled();

    fireEvent.change(screen.getByPlaceholderText('请输入 11 位手机号'), {
      target: { value: ' 13800138000 ' },
    });
    fireEvent.click(screen.getByTestId('address-submit'));
    await waitFor(() => expect(consumerMock.createAddress).toHaveBeenCalledTimes(1));
    expect(consumerMock.createAddress).toHaveBeenCalledWith({
      recipient: '王五',
      phone: '13800138000',
      province: '江苏省',
      city: '南京市',
      detail: '中山路 3 号',
      is_default: false,
    });
    expect(await screen.findByTestId('address-success')).toHaveTextContent('地址已新增');
  });

  it('edits an existing address and shows empty state when none exist', async () => {
    const first = renderPage();
    await screen.findByTestId('address-card-addr-1');
    fireEvent.click(within(screen.getByTestId('address-card-addr-1')).getByRole('button', { name: /编\s*辑/ }));
    const detailInput = screen.getByDisplayValue('文三路 1 号');
    fireEvent.change(detailInput, { target: { value: '文三路 99 号' } });
    fireEvent.click(screen.getByTestId('address-submit'));
    await waitFor(() => expect(consumerMock.updateAddress).toHaveBeenCalledTimes(1));
    expect(consumerMock.updateAddress.mock.calls[0][0]).toBe('addr-1');
    expect(consumerMock.updateAddress.mock.calls[0][1]).toMatchObject({ detail: '文三路 99 号' });
    first.unmount();

    consumerMock.listAddresses.mockResolvedValueOnce({ items: [], total: 0, page: 1, page_size: 100 });
    renderPage();
    expect(await screen.findByText('暂无收货地址')).toBeInTheDocument();
  });
});
