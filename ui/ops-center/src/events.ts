import type { ActiveFault, FaultEventType } from './types';

const EVENT_TYPES: FaultEventType[] = [
  'fault.injected',
  'fault.correcting',
  'fault.recovered',
  'fault.recovery_timeout',
  'fault.failed',
];

const BACKOFF_START_MS = 1_000;
const BACKOFF_MAX_MS = 30_000;

// Assina /api/events (SSE). O EventSource reconecta sozinho após queda, mas para de vez (CLOSED)
// quando o servidor responde algo que não é SSE (ex.: 502 do nginx durante o restart do ops-control).
// Nesse caso recriamos a conexão com backoff. Devolve a função de cancelamento.
export function subscribe(
  onEvent: (type: FaultEventType, fault: ActiveFault) => void,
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
      current.addEventListener(type, (event) => {
        let fault: ActiveFault;
        try {
          fault = JSON.parse((event as MessageEvent<string>).data) as ActiveFault;
        } catch (error) {
          console.warn(`Evento SSE malformado ignorado (${type}):`, error);
          return;
        }
        onEvent(type, fault);
      });
    }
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
