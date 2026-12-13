import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { subscribe } from './events';
import type { ActiveFault } from './types';

class FakeEventSource {
  static CONNECTING = 0;
  static OPEN = 1;
  static CLOSED = 2;
  static instances: FakeEventSource[] = [];

  readyState = FakeEventSource.CONNECTING;
  onopen: ((event: Event) => void) | null = null;
  onerror: ((event: Event) => void) | null = null;
  closeCalls = 0;
  private listeners = new Map<string, (event: MessageEvent<string>) => void>();

  constructor(readonly url: string) {
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: (event: MessageEvent<string>) => void) {
    this.listeners.set(type, listener);
  }

  close() {
    this.closeCalls++;
    this.readyState = FakeEventSource.CLOSED;
  }

  emitData(type: string, data: string) {
    this.listeners.get(type)?.({ data } as MessageEvent<string>);
  }

  failPermanently() {
    this.readyState = FakeEventSource.CLOSED;
    this.onerror?.(new Event('error'));
  }
}

const fault: ActiveFault = {
  id: 'f1',
  faultId: 'http-500',
  params: { percent: '30' },
  startedAt: '2026-12-13T10:00:00Z',
  expiresAt: null,
  state: 'RECOVERED',
  recovery: { checks: [] },
};

describe('events.subscribe', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    FakeEventSource.instances = [];
    vi.stubGlobal('EventSource', FakeEventSource);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('recria o EventSource após 1 s quando a conexão fica CLOSED', () => {
    subscribe(() => {});
    expect(FakeEventSource.instances).toHaveLength(1);

    FakeEventSource.instances[0].failPermanently();
    vi.advanceTimersByTime(999);
    expect(FakeEventSource.instances).toHaveLength(1);

    vi.advanceTimersByTime(1);
    expect(FakeEventSource.instances).toHaveLength(2);
    expect(FakeEventSource.instances[1].url).toBe('/api/events');
  });

  it('não recria o EventSource depois do unsubscribe', () => {
    const unsubscribe = subscribe(() => {});
    const first = FakeEventSource.instances[0];

    first.failPermanently();
    unsubscribe();
    vi.advanceTimersByTime(60_000);

    expect(FakeEventSource.instances).toHaveLength(1);
    expect(first.closeCalls).toBeGreaterThan(0);
  });

  it('ignora payload malformado sem lançar e sem chamar onEvent', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const onEvent = vi.fn();
    subscribe(onEvent);

    expect(() =>
      FakeEventSource.instances[0].emitData('fault.recovered', '{não é json'),
    ).not.toThrow();

    expect(onEvent).not.toHaveBeenCalled();
    expect(warn).toHaveBeenCalledTimes(1);
  });

  it('entrega o fault parseado para um evento fault.recovered válido', () => {
    const onEvent = vi.fn();
    subscribe(onEvent);

    FakeEventSource.instances[0].emitData('fault.recovered', JSON.stringify(fault));

    expect(onEvent).toHaveBeenCalledTimes(1);
    expect(onEvent).toHaveBeenCalledWith('fault.recovered', fault);
  });
});
