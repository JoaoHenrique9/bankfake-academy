import type { ActiveFault, FaultEventType } from './types';

const EVENT_TYPES: FaultEventType[] = [
  'fault.injected',
  'fault.correcting',
  'fault.recovered',
  'fault.recovery_timeout',
  'fault.failed',
];

// Assina /api/events (SSE). O EventSource reconecta sozinho após queda; devolve a função de cancelamento.
export function subscribe(
  onEvent: (type: FaultEventType, fault: ActiveFault) => void,
): () => void {
  const source = new EventSource('/api/events');
  for (const type of EVENT_TYPES) {
    source.addEventListener(type, (event) => {
      const fault = JSON.parse((event as MessageEvent<string>).data) as ActiveFault;
      onEvent(type, fault);
    });
  }
  return () => source.close();
}
