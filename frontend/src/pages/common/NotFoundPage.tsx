import { Button } from 'antd';
import { useLocation, useNavigate } from 'react-router-dom';
import { StateView } from '@/components/states/StateView';

export function NotFoundPage() {
  const navigate = useNavigate();
  const location = useLocation();
  return (
    <StateView
      kind="not-found"
      title="404 · 页面不存在"
      description={`未找到路径 ${location.pathname} 对应的页面，或该内容对当前账号不可见。`}
      action={<Button onClick={() => navigate('/')}>返回首页</Button>}
    />
  );
}
