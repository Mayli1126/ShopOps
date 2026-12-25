import { act, renderHook } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { useIdempotentAction } from './useIdempotentAction';

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('useIdempotentAction', () => {
  it('blocks duplicate clicks while pending and creates a new key after success', async () => {
    const keys: string[] = [];
    const first = deferred<string>();
    const second = deferred<string>();
    let calls = 0;

    const { result } = renderHook(() =>
      useIdempotentAction('create-product', async (key) => {
        keys.push(key);
        calls += 1;
        return calls === 1 ? first.promise : second.promise;
      }),
    );

    let firstRun!: Promise<string | undefined>;
    await act(async () => {
      firstRun = result.current.run();
    });
    const duplicate = await act(async () => result.current.run());
    expect(duplicate).toBeUndefined();
    expect(keys).toHaveLength(1);
    expect(result.current.pending).toBe(true);

    await act(async () => {
      first.resolve('ok-1');
      await firstRun;
    });
    expect(result.current.pending).toBe(false);
    expect(result.current.lastResult).toBe('ok-1');

    let nextRun!: Promise<string | undefined>;
    await act(async () => {
      nextRun = result.current.run();
    });
    await act(async () => {
      second.resolve('ok-2');
      await nextRun;
    });
    expect(keys).toHaveLength(2);
    expect(keys[0]).not.toBe(keys[1]);
  });

  it('reuses the same idempotency key when retrying a failed operation', async () => {
    const keys: string[] = [];
    let calls = 0;
    const { result } = renderHook(() =>
      useIdempotentAction('create-order', async (key) => {
        keys.push(key);
        calls += 1;
        if (calls === 1) throw new Error('first attempt failed');
        return 'retried';
      }),
    );

    await act(async () => {
      await result.current.run();
    });
    expect(result.current.error).toBeInstanceOf(Error);

    await act(async () => {
      await result.current.retry();
    });
    expect(keys).toHaveLength(2);
    expect(keys[0]).toBe(keys[1]);
    expect(result.current.lastResult).toBe('retried');
  });

  it('resets the key when scope key changes', async () => {
    const keys: string[] = [];
    const { result, rerender } = renderHook(
      ({ scope }) =>
        useIdempotentAction(scope, async (key) => {
          keys.push(key);
          if (keys.length === 1) throw new Error('fail');
          return 'ok';
        }),
      { initialProps: { scope: 'order-1' } },
    );

    await act(async () => {
      await result.current.run();
    });
    rerender({ scope: 'order-2' });
    await act(async () => {
      await result.current.run();
    });
    expect(keys).toHaveLength(2);
    expect(keys[0]).not.toBe(keys[1]);
  });
});
