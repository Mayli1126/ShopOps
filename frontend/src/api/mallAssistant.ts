import { apiData } from './client';

export type StoreCsTone = 'FRIENDLY' | 'CONCISE' | 'PROFESSIONAL';

export interface StoreCsSettings {
  store_id: string;
  ai_enabled: boolean;
  welcome_message: string;
  quick_questions: string[];
  tone: StoreCsTone;
  handoff_message: string;
  updated_by?: string | null;
  updated_at?: string | null;
}

export interface MallAssistantConfig {
  store_id: string;
  ai_enabled: boolean;
  welcome_message: string;
  quick_questions: string[];
  tone: StoreCsTone;
  handoff_message: string;
}

export interface MallAssistantCitation {
  document_id?: string | null;
  title: string;
  doc_type?: string | null;
  source?: string | null;
  snippet: string;
  scope_override?: boolean;
}

export interface MallAssistantHistoryItem {
  role: 'user' | 'assistant';
  content: string;
}

export interface MallAssistantChatRequest {
  store_id: string;
  message: string;
  product_id?: string;
  order_id?: string;
  history?: MallAssistantHistoryItem[];
}

export interface MallAssistantChatResponse {
  reply: string;
  citations: MallAssistantCitation[];
  should_handoff: boolean;
  handoff_reason?: string | null;
  handoff_message: string;
  suggested_action?: string | null;
  model_used: boolean;
}

export interface StoreCsSettingsUpdateInput {
  store_id: string;
  ai_enabled: boolean;
  welcome_message: string;
  quick_questions: string[];
  tone: StoreCsTone;
  handoff_message: string;
}

export const mallAssistantApi = {
  getConfig(storeId: string, signal?: AbortSignal): Promise<MallAssistantConfig> {
    return apiData<MallAssistantConfig>(
      `/api/agent/mall-assistant/config?store_id=${encodeURIComponent(storeId)}`,
      { storeScoped: false, signal },
    );
  },

  chat(body: MallAssistantChatRequest, signal?: AbortSignal): Promise<MallAssistantChatResponse> {
    return apiData<MallAssistantChatResponse>('/api/agent/mall-assistant/chat', {
      method: 'POST',
      body,
      storeScoped: false,
      timeoutMs: 45000,
      signal,
    });
  },

  getStoreSettings(storeId: string, signal?: AbortSignal): Promise<StoreCsSettings> {
    return apiData<StoreCsSettings>(
      `/api/agent/store-cs-settings?store_id=${encodeURIComponent(storeId)}`,
      { storeScoped: true, signal },
    );
  },

  updateStoreSettings(body: StoreCsSettingsUpdateInput): Promise<StoreCsSettings> {
    return apiData<StoreCsSettings>('/api/agent/store-cs-settings', {
      method: 'PUT',
      body,
      storeScoped: true,
    });
  },
};
