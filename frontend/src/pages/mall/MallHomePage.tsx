import { PlaceholderPage } from '@/pages/common/PlaceholderPage';
import { findRouteSpec } from '@/app/routeConfig';

export function MallHomePage() {
  const spec = findRouteSpec('/');
  if (!spec) return null;
  return <PlaceholderPage route={spec} />;
}
