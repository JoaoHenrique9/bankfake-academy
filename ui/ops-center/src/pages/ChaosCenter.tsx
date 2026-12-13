import { useCallback, useEffect, useRef, useState } from 'react';
import { correct, correctAll, getActive, getCatalog, inject } from '../api';
import { ActiveFaultRow } from '../components/ActiveFaultRow';
import { defaultParams } from '../components/FaultCard';
import { subscribe } from '../events';
import type { ActiveFault, FaultDescriptor, FaultEventType } from '../types';

// Linhas recuperadas ficam visíveis por um tempo e depois saem da lista.
const RECOVERED_VISIBLE_MS = 30_000;
const CUSTOM_ENDPOINT = 'custom-endpoint';

function errorText(error: unknown): string {
  return error instanceof Error ? error.message : 'Erro inesperado.';
}

function upsertFault(list: ActiveFault[], fault: ActiveFault): ActiveFault[] {
  const index = list.findIndex((item) => item.id === fault.id);
  if (index < 0) return [...list, fault];
  const next = [...list];
  next[index] = fault;
  return next;
}

// Mescla a foto do servidor sem sobrescrever o que já chegou pelo SSE.
function mergeSnapshot(current: ActiveFault[], snapshot: ActiveFault[]): ActiveFault[] {
  return snapshot.reduce(
    (acc, fault) => (acc.some((item) => item.id === fault.id) ? acc : [...acc, fault]),
    current,
  );
}

export function ChaosCenter() {
  const [catalog, setCatalog] = useState<FaultDescriptor[]>([]);
  const [faults, setFaults] = useState<ActiveFault[]>([]);
  const [selected, setSelected] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const hideTimers = useRef(new Map<string, ReturnType<typeof setTimeout>>());

  const nameOf = (faultId: string): string => {
    if (faultId === CUSTOM_ENDPOINT) return 'Falha por endpoint';
    return catalog.find((item) => item.id === faultId)?.name ?? faultId;
  };

  const scheduleHide = useCallback((id: string) => {
    const timers = hideTimers.current;
    clearTimeout(timers.get(id));
    timers.set(
      id,
      setTimeout(() => {
        timers.delete(id);
        setFaults((prev) => prev.filter((f) => !(f.id === id && f.state === 'RECOVERED')));
      }, RECOVERED_VISIBLE_MS),
    );
  }, []);

  const handleEvent = useCallback(
    (_type: FaultEventType, fault: ActiveFault) => {
      setFaults((prev) => upsertFault(prev, fault));
      if (fault.state === 'RECOVERED') scheduleHide(fault.id);
    },
    [scheduleHide],
  );

  useEffect(() => {
    let cancelled = false;
    const unsubscribe = subscribe(handleEvent);

    getCatalog()
      .then((items) => {
        if (!cancelled) setCatalog(items);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorText(err));
      });

    getActive()
      .then((active) => {
        if (!cancelled) setFaults((prev) => mergeSnapshot(prev, active));
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorText(err));
      });

    const timers = hideTimers.current;
    return () => {
      cancelled = true;
      unsubscribe();
      timers.forEach((timer) => clearTimeout(timer));
      timers.clear();
    };
  }, [handleEvent]);

  const toggleSelected = (faultId: string) =>
    setSelected((prev) =>
      prev.includes(faultId) ? prev.filter((id) => id !== faultId) : [...prev, faultId],
    );

  const handleInjectSelected = async () => {
    setBusy(true);
    setError(null);
    const failures: string[] = [];
    const injected: string[] = [];
    for (const descriptor of catalog.filter((item) => selected.includes(item.id))) {
      try {
        const fault = await inject(descriptor.id, defaultParams(descriptor));
        setFaults((prev) => upsertFault(prev, fault));
        injected.push(descriptor.id);
      } catch (err) {
        failures.push(`${descriptor.name}: ${errorText(err)}`);
      }
    }
    setSelected((prev) => prev.filter((id) => !injected.includes(id)));
    if (failures.length > 0) setError(failures.join(' · '));
    setBusy(false);
  };

  const handleCorrect = async (activeId: string) => {
    setError(null);
    try {
      await correct(activeId);
    } catch (err) {
      setError(errorText(err));
    }
  };

  const handleCorrectAll = async () => {
    setError(null);
    try {
      await correctAll();
    } catch (err) {
      setError(errorText(err));
    }
  };

  return (
    <>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}

      <section className="layer-group">
        <h2>Injetar falhas</h2>
        <div className="checklist">
          {catalog.map((item) => (
            <label key={item.id} className="check-option">
              <input
                type="checkbox"
                checked={selected.includes(item.id)}
                disabled={!item.available}
                onChange={() => toggleSelected(item.id)}
              />
              {item.name}
              {!item.available && item.unavailableReason && (
                <span className="fault-unavailable"> — {item.unavailableReason}</span>
              )}
            </label>
          ))}
        </div>
        <button
          type="button"
          disabled={selected.length === 0 || busy}
          onClick={handleInjectSelected}
        >
          Injetar selecionadas
        </button>
      </section>

      <section className="layer-group">
        <div className="section-head">
          <h2>Falhas ativas</h2>
          <button type="button" disabled={faults.length === 0} onClick={handleCorrectAll}>
            Desligar todas
          </button>
        </div>
        {faults.length === 0 ? (
          <p className="muted">Nenhuma falha ativa.</p>
        ) : (
          <ul className="active-faults" aria-label="Falhas ativas">
            {faults.map((fault) => (
              <ActiveFaultRow
                key={fault.id}
                fault={fault}
                name={nameOf(fault.faultId)}
                onCorrect={handleCorrect}
              />
            ))}
          </ul>
        )}
      </section>
    </>
  );
}
