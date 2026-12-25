import userEvent from '@testing-library/user-event';
import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '@/api/errors';
import type { StateKind } from '@/types';
import { StateView } from './StateView';

const ALL_KINDS: StateKind[] = [
  'loading',
  'empty',
  'error',
  'forbidden',
  'not-found',
  'disabled',
  'out-of-stock',
  'sold-out-limit',
  'payment-pending',
  'approval-waiting',
  'executing',
  'execution-failed',
  'manual-takeover',
];

describe('StateView', () => {
  it('renders every required UI state kind', () => {
    for (const kind of ALL_KINDS) {
      const { container, unmount } = render(<StateView kind={kind} />);
      expect(container.querySelector(`[data-state="${kind}"]`)).toBeTruthy();
      unmount();
    }
  });

  it('shows readable error code/description/trace and calls retry', async () => {
    const user = userEvent.setup();
    const onRetry = vi.fn();
    const error = new ApiError({
      code: 'INVENTORY_INSUFFICIENT',
      httpStatus: 409,
      traceId: 'trace-state-1',
    });
    render(<StateView kind="error" error={error} onRetry={onRetry} />);

    expect(screen.getByText(/库存不足/)).toBeInTheDocument();
    expect(screen.getByTestId('state-error-meta')).toHaveTextContent('INVENTORY_INSUFFICIENT');
    expect(screen.getByTestId('state-error-meta')).toHaveTextContent('trace-state-1');
    await user.click(screen.getByRole('button', { name: /重试/ }));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('disables retry while retrying or executing', () => {
    const { rerender } = render(
      <StateView kind="error" onRetry={vi.fn()} retrying />,
    );
    expect(screen.getByRole('button', { name: /重试/ })).toBeDisabled();

    rerender(<StateView kind="executing" onRetry={vi.fn()} />);
    expect(screen.getByRole('button', { name: /重试/ })).toBeDisabled();
  });

  it('renders approval waiting and manual takeover as explicit non-success states', () => {
    const { rerender } = render(<StateView kind="approval-waiting" description="等待审批结果" />);
    expect(screen.getByText('等待审批结果')).toBeInTheDocument();
    rerender(<StateView kind="manual-takeover" />);
    expect(screen.getByText('需要人工接管')).toBeInTheDocument();
  });
});
