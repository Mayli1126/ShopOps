let selectedStoreId: string | null = null;

export function getRequestStoreId(): string | null {
  return selectedStoreId;
}

export function setRequestStoreId(storeId: string | null): void {
  selectedStoreId = storeId;
}

export function clearRequestStoreId(): void {
  selectedStoreId = null;
}
