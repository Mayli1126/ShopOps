import { apiData } from './client';
import type { ActionProposalResponse } from './types';

export interface OpsActionRequestOptions {
  signal?: AbortSignal;
}

export interface ActionProposalInput {
  action_type: string;
  approval_mode: 'APPROVAL' | 'CONFIRMATION';
  params: Record<string, unknown>;
  summary?: string;
  evidence?: Record<string, unknown>;
}

export const opsActionsApi = {
  createProposal(
    body: ActionProposalInput,
    idempotencyKey: string,
    options: OpsActionRequestOptions = {},
  ): Promise<ActionProposalResponse> {
    return apiData<ActionProposalResponse>('/api/ops/actions', {
      storeScoped: true,
      method: 'POST',
      body,
      idempotencyKey,
      signal: options.signal,
    });
  },
};
