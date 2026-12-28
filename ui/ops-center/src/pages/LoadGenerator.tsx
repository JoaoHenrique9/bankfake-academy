import { useCallback, useEffect, useState } from 'react';
import { getLoad, startLoad, stopLoad } from '../api';
import { LineChart, type Series } from '../components/LineChart';
import { LoadForm } from '../components/LoadForm';
import { subscribe } from '../events';
import { errorText, formatClock, formatCount, formatDecimal, formatMs } from '../format';
import type { LoadConfig, LoadStatus, LoadTick } from '../types';
import { usePortal } from '../usePortal';

const MAX_POINTS = 300;
// O SSE traz um ponto por segundo; esta consulta cobre o que se perde se a conexão cair.
const RESYNC_MS = 10_000;

const STATES: Record<LoadStatus['state'], string> = {
  STARTING: 'Preparando contas',
  RUNNING: 'Em execução',
  FINISHED: 'Concluída',
  STOPPED: 'Parada',
};

const RPS_SERIES: Series<LoadTick>[] = [
  { key: 'achieved', label: 'respostas/s', color: 'var(--series-1)', value: (t) => t.achievedRps },
  { key: 'target', label: 'alvo', color: 'var(--series-2)', value: (t) => t.targetRps },
  { key: 'errors', label: 'erros/s', color: 'var(--series-3)', value: (t) => t.errorRps },
];

const LATENCY_SERIES: Series<LoadTick>[] = [
  { key: 'p50', label: 'p50', color: 'var(--series-1)', value: (t) => t.p50Ms },
  { key: 'p95', label: 'p95', color: 'var(--series-2)', value: (t) => t.p95Ms },
  { key: 'p99', label: 'p99', color: 'var(--series-3)', value: (t) => t.p99Ms },
];

const isLive = (load: LoadStatus | null) => load?.state === 'STARTING' || load?.state === 'RUNNING';

// Junta a série que já está na tela com a que chegou (um ponto do SSE ou a foto inteira), sem repetir segundos.
export function mergeLoad(current: LoadStatus | null, next: LoadStatus): LoadStatus {
  if (current?.id !== next.id) return next;
  const bySecond = new Map([...current.series, ...next.series].map((t) => [t.second, t]));
  const series = [...bySecond.values()].sort((a, b) => a.second - b.second).slice(-MAX_POINTS);
  // Uma resposta atrasada do GET não pode reabrir uma carga que o SSE já deu como encerrada.
  const ended = !isLive(current) && isLive(next);
  return { ...(ended ? current : next), series };
}

export function LoadGenerator() {
  const { portal } = usePortal();
  const [load, setLoad] = useState<LoadStatus | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const live = isLive(load);

  const resync = useCallback(async () => {
    const status = await getLoad();
    // 204 com uma carga na tela: o ops-control reiniciou e ela se perdeu.
    setLoad((prev) =>
      status ? mergeLoad(prev, status) : prev && isLive(prev) ? { ...prev, state: 'STOPPED' } : prev,
    );
  }, []);

  useEffect(() => {
    let cancelled = false;
    const unsubscribe = subscribe(
      () => undefined,
      (status) => setLoad((prev) => mergeLoad(prev, status)),
    );
    resync().catch((err: unknown) => {
      if (!cancelled) setError(errorText(err));
    });
    return () => {
      cancelled = true;
      unsubscribe();
    };
  }, [resync]);

  useEffect(() => {
    if (!live) return undefined;
    const timer = setInterval(() => void resync().catch(() => undefined), RESYNC_MS);
    return () => clearInterval(timer);
  }, [live, resync]);

  const start = async (config: LoadConfig) => {
    setPending(true);
    setError(null);
    try {
      const status = await startLoad(config);
      setLoad((prev) => mergeLoad(prev, status));
    } catch (err) {
      setError(errorText(err));
    } finally {
      setPending(false);
    }
  };

  const stop = async () => {
    setError(null);
    try {
      await stopLoad();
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
        <h2>Configurar</h2>
        <LoadForm profile={portal?.profile ?? null} busy={pending || live} onStart={start} />
      </section>
      {(live || pending) && (
        <p>
          <button type="button" onClick={stop}>
            Parar carga
          </button>
        </p>
      )}
      {load && <Results load={load} />}
    </>
  );
}

function Results({ load }: { load: LoadStatus }) {
  const { totals, series, config } = load;
  const elapsed = Math.min(series.at(-1)?.second ?? 0, config.durationSeconds);
  const statuses = Object.entries(totals.byStatus);
  return (
    <section className="layer-group" aria-label="Resultados da carga">
      <h2>Resultados</h2>
      <p role="status">
        {STATES[load.state]} · {formatClock(elapsed)} de {formatClock(config.durationSeconds)}
      </p>
      <div className="tiles">
        <Stat label="Requisições" value={formatCount(totals.sent)} />
        <Stat label="p50" value={formatMs(totals.p50Ms)} />
        <Stat label="p95" value={formatMs(totals.p95Ms)} />
        <Stat label="p99" value={formatMs(totals.p99Ms)} />
      </div>
      {totals.dropped > 0 && (
        <p className="warn">
          {formatCount(totals.dropped)} requisições não saíram porque todos os usuários estavam ocupados.
          Aumente os usuários ou reduza o ritmo.
        </p>
      )}
      <div className="charts">
        <LineChart
          title="Ritmo (por segundo)"
          points={series}
          series={RPS_SERIES}
          x={(t) => t.second}
          formatX={formatClock}
          formatY={(v) => (v >= 10 || Number.isInteger(v) ? formatCount(v) : formatDecimal(v))}
        />
        <LineChart
          title="Latência (últimos 5 s)"
          points={series}
          series={LATENCY_SERIES}
          x={(t) => t.second}
          formatX={formatClock}
          formatY={formatMs}
        />
      </div>
      {statuses.length > 0 && (
        <table className="status-table">
          <caption>Respostas por status</caption>
          <thead>
            <tr>
              <th>Status</th>
              <th>Respostas</th>
            </tr>
          </thead>
          <tbody>
            {statuses.map(([status, count]) => (
              <tr key={status}>
                <td>{status}</td>
                <td>{formatCount(count)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

function Stat({ label, value }: { label: string; value: string }) {
  return (
    <div className="tile">
      <span className="muted">{label}</span>
      <strong>{value}</strong>
    </div>
  );
}
