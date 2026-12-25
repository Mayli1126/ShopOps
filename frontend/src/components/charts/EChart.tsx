import { useEffect, useRef } from 'react';
import * as echarts from 'echarts';
import type { EChartsOption } from 'echarts';
import { Empty } from 'antd';

export interface EChartProps {
  option: EChartsOption | null;
  height?: number | string;
  loading?: boolean;
  ariaLabel?: string;
  emptyText?: string;
  className?: string;
}

/** Lightweight ECharts wrapper; T04 only provides the placeholder API, no fake data. */
export function EChart({
  option,
  height = 320,
  loading = false,
  ariaLabel = '图表',
  emptyText = '暂无图表数据（占位，待接后端）',
  className,
}: EChartProps) {
  const containerRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!option || !containerRef.current || loading) return undefined;
    const instance = echarts.init(containerRef.current);
    instance.setOption(option);
    let observer: ResizeObserver | null = null;
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(() => instance.resize());
      observer.observe(containerRef.current);
    }
    return () => {
      observer?.disconnect();
      instance.dispose();
    };
  }, [loading, option]);

  if (!option) {
    return (
      <div className={className} style={{ minHeight: typeof height === 'number' ? height : undefined }}>
        <Empty description={emptyText} />
      </div>
    );
  }

  return (
    <div
      ref={containerRef}
      className={className}
      role="img"
      aria-label={ariaLabel}
      aria-busy={loading}
      style={{ width: '100%', height }}
    />
  );
}
