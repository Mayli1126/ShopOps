import { Component, type ErrorInfo, type ReactNode } from 'react';
import { StateView } from '@/components/states/StateView';

interface AppErrorBoundaryProps {
  children: ReactNode;
}

interface AppErrorBoundaryState {
  hasError: boolean;
}

export class AppErrorBoundary extends Component<AppErrorBoundaryProps, AppErrorBoundaryState> {
  state: AppErrorBoundaryState = { hasError: false };

  static getDerivedStateFromError(): AppErrorBoundaryState {
    return { hasError: true };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    // Avoid printing sensitive state; keep the boundary observable for local debugging.
    if (import.meta.env.DEV) {
      console.error('UI render error', error.name, info.componentStack ? 'component-stack' : '');
    }
  }

  render() {
    if (this.state.hasError) {
      return (
        <StateView
          kind="execution-failed"
          title="页面渲染异常"
          description="页面发生了未预期的渲染错误，请刷新页面重试。"
          action={
            <button type="button" onClick={() => window.location.reload()}>
              刷新页面
            </button>
          }
        />
      );
    }
    return this.props.children;
  }
}
