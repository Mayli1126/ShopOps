import { render } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const { initMock, setOptionMock, resizeMock, disposeMock } = vi.hoisted(() => ({
  initMock: vi.fn(),
  setOptionMock: vi.fn(),
  resizeMock: vi.fn(),
  disposeMock: vi.fn(),
}));

vi.mock('echarts', () => ({
  init: initMock,
}));

import { EChart } from './EChart';

describe('EChart', () => {
  beforeEach(() => {
    initMock.mockReset();
    setOptionMock.mockReset();
    resizeMock.mockReset();
    disposeMock.mockReset();
    initMock.mockReturnValue({
      setOption: setOptionMock,
      resize: resizeMock,
      dispose: disposeMock,
    });
  });

  it('shows placeholder empty state when option is null', () => {
    const { getByText } = render(<EChart option={null} />);
    expect(getByText(/暂无图表数据/)).toBeInTheDocument();
    expect(initMock).not.toHaveBeenCalled();
  });

  it('initializes and disposes ECharts instance when option exists', () => {
    const { getByRole, unmount } = render(
      <EChart option={{ series: [] }} ariaLabel="测试图表" height={200} />,
    );
    expect(getByRole('img', { name: '测试图表' })).toBeInTheDocument();
    expect(initMock).toHaveBeenCalledTimes(1);
    expect(setOptionMock).toHaveBeenCalledWith({ series: [] });
    unmount();
    expect(disposeMock).toHaveBeenCalledTimes(1);
  });
});
