import type { components as AgentComponents } from './generated/agent';
import type { components as JavaComponents } from './generated/java';

export type AuthTokens = JavaComponents['schemas']['AuthTokens'];
export type MeResult = JavaComponents['schemas']['MeResult'];
export type Store = JavaComponents['schemas']['Store'];
export type StoreMember = JavaComponents['schemas']['StoreMember'];
export type StoreMemberRole = StoreMember['role'];
export type MemberStatus = StoreMember['status'];
export type OperationAccepted = JavaComponents['schemas']['OperationAccepted'];
export type MallStore = JavaComponents['schemas']['MallStore'];
export type MallCategory = JavaComponents['schemas']['Category'];
export type MallProduct = JavaComponents['schemas']['MallProduct'];
export type MallProductDetail = JavaComponents['schemas']['MallProductDetail'];
export type MallProductSku = JavaComponents['schemas']['MallProductSku'];
export type Cart = JavaComponents['schemas']['Cart'];
export type CartItem = JavaComponents['schemas']['CartItem'];
export type Address = JavaComponents['schemas']['Address'];
export type CheckoutPreview = JavaComponents['schemas']['CheckoutPreview'];
export type CheckoutPreviewItem = JavaComponents['schemas']['CheckoutPreviewItem'];
export type Order = JavaComponents['schemas']['Order'];
export type OrderItem = JavaComponents['schemas']['OrderItem'];
export type OrderStatus = Order['status'];
export type Payment = JavaComponents['schemas']['Payment'];
export type Refund = JavaComponents['schemas']['Refund'];
export type AddressSnapshot = JavaComponents['schemas']['AddressSnapshot'];
export type ApprovalRequest = JavaComponents['schemas']['ApprovalRequest'];
export type ApprovalEvent = JavaComponents['schemas']['ApprovalEvent'];
export type ApprovalDecisionResponse = JavaComponents['schemas']['ApprovalDecisionResponse'];
export type ApprovalMode = ApprovalRequest['approval_mode'];
export type ApprovalStatus = ApprovalRequest['status'];
export type ApprovalActionType = ApprovalRequest['action_type'];
export type ApprovalBizType = NonNullable<ApprovalRequest['biz_type']>;
export type ApprovalRiskLevel = NonNullable<ApprovalRequest['risk_level']>;
export type ApprovalEventType = ApprovalEvent['event_type'];
export type ActionCatalog = JavaComponents['schemas']['ActionCatalog'];
export type PageData<T> = {
  items: T[];
  total: number;
  page: number;
  page_size: number;
};

export type RunStatus = AgentComponents['schemas']['RunStatus'];
export type RunEventType = AgentComponents['schemas']['RunEventType'];
export type RunDetail = AgentComponents['schemas']['RunDetail'];
export type RunSseEvent = Omit<AgentComponents['schemas']['RunSseEvent'], 'payload'> & {
  payload: Record<string, unknown>;
};
