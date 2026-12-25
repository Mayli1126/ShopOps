import { Button } from 'antd';
import { useNavigate } from 'react-router-dom';
import { StateView } from '@/components/states/StateView';

export function ForbiddenPage() {
  const navigate = useNavigate();
  return (
    <StateView
      kind="forbidden"
      title="无权限访问"
      description="当前账号或当前店铺角色无权访问该页面。前端仅隐藏入口，最终权限由后端校验。"
      action={<Button onClick={() => navigate('/')}>返回首页</Button>}
    />
  );
}
