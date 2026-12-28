import type {
  ActiveFault,
  EndpointRule,
  FaultDescriptor,
  LoadConfig,
  LoadStatus,
  Overview,
  Portal,
} from './types';

const BASE = '/api';

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`${BASE}${path}`, init);
  if (!response.ok) {
    throw new Error(await errorMessage(response));
  }
  if (response.status === 204 || response.status === 202) {
    return undefined as T;
  }
  return (await response.json()) as T;
}

// Prefere `message` (contrato do ops-control), depois `detail` (problem+json), depois o status.
async function errorMessage(response: Response): Promise<string> {
  try {
    const body = (await response.json()) as { message?: string; detail?: string };
    if (body.message) return body.message;
    if (body.detail) return body.detail;
  } catch {
    // corpo não é JSON: cai no status
  }
  return response.statusText || `HTTP ${response.status}`;
}

const json = (method: string, body: unknown): RequestInit => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
});

export function getCatalog(): Promise<FaultDescriptor[]> {
  return request<FaultDescriptor[]>('/faults/catalog');
}

export function getActive(): Promise<ActiveFault[]> {
  return request<ActiveFault[]>('/faults/active');
}

export function inject(
  faultId: string,
  params: Record<string, string>,
  durationSeconds?: number,
): Promise<ActiveFault> {
  return request<ActiveFault>('/faults', json('POST', { faultId, params, durationSeconds }));
}

export function correct(activeId: string): Promise<void> {
  return request<void>(`/faults/${encodeURIComponent(activeId)}`, { method: 'DELETE' });
}

export function correctAll(): Promise<void> {
  return request<void>('/faults', { method: 'DELETE' });
}

export function createEndpointRule(
  service: string,
  rule: EndpointRule,
  durationSeconds?: number,
): Promise<ActiveFault> {
  return request<ActiveFault>(
    '/endpoint-rules',
    json('POST', { service, rule, durationSeconds }),
  );
}

export function getOverview(): Promise<Overview> {
  return request<Overview>('/overview');
}

export function getPortal(): Promise<Portal> {
  return request<Portal>('/portal');
}

// Carga atual ou a última; undefined (204) se nunca houve.
export function getLoad(): Promise<LoadStatus | undefined> {
  return request<LoadStatus | undefined>('/load');
}

export function startLoad(config: LoadConfig): Promise<LoadStatus> {
  return request<LoadStatus>('/load', json('POST', config));
}

export function stopLoad(): Promise<void> {
  return request<void>('/load', { method: 'DELETE' });
}
