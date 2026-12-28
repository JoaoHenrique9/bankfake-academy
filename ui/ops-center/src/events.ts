import type { ActiveFault, FaultEventType, LoadStatus } from './types';

const EVENT_TYPES: FaultEventType[] = [
  'fault.injected',
  'fault.correcting',
  'fault.recovered',
  'fault.recovery_timeout',
  'fault.failed',
];

const LOAD_EVENT = 'load.progress';

const BACKOFF_START_MS = 1_000;
const BACKOFF_MAX_MS = 30_000;

function listen<T>(source: EventSource, type: string, handler: (payload: T) => void) {
  source.addEventListener(type, (event) => {
    let payload: T;
    try {
      payload = JSON.parse((event as MessageEvent<string>).data) as T;
    } catch (error) {
      console.warn(`Evento SSE malformado ignorado (${type}):`, error);
      return;
    }
    handler(payload);
  });
}

// Assina /api/events (SSE). O EventSource reconecta sozinho após queda, mas para de vez (CLOSED)
// quando o servidor responde algo que não é SSE (ex.: 502 do nginx durante o restart do ops-control).
// Nesse caso recriamos a conexão com backoff. Devolve a função de cancelamento.
export function subscribe(
  onEvent: (type: FaultEventType, fault: ActiveFault) => void,
  onLoad?: (status: LoadStatus) => void,
): () => void {
  let source: EventSource | null = null;
  let retryTimer: ReturnType<typeof setTimeout> | null = null;
  let backoffMs = BACKOFF_START_MS;
  let unsubscribed = false;

  const scheduleRetry = () => {
    const delay = backoffMs;
    backoffMs = Math.min(backoffMs * 2, BACKOFF_MAX_MS);
    retryTimer = setTimeout(() => {
      retryTimer = null;
      if (!unsubscribed) connect();
    }, delay);
  };

  const connect = () => {
    const current = new EventSource('/api/events');
    source = current;
    for (const type of EVENT_TYPES) {
      listen<ActiveFault>(current, type, (fault) => onEvent(type, fault));
    }
    if (onLoad) listen<LoadStatus>(current, LOAD_EVENT, onLoad);
    current.onopen = () => {
      backoffMs = BACKOFF_START_MS;
    };
    current.onerror = () => {
      if (unsubscribed || current.readyState !== EventSource.CLOSED) return;
      current.close();
      if (source === current) source = null;
      scheduleRetry();
    };
  };

  connect();

  return () => {
    unsubscribed = true;
    if (retryTimer !== null) {
      clearTimeout(retryTimer);
      retryTimer = null;
    }
    source?.close();
    source = null;
  };
}
