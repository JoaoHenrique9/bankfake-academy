import { useCallback, useEffect, useRef, useState } from 'react';
import { getCatalog, getOverview } from '../api';
import { AlertList } from '../components/AlertList';
import { ComponentCard } from '../components/ComponentCard';
import { StatusPill } from '../components/StatusPill';
import { subscribe } from '../events';
import { errorText, formatTime } from '../format';
import type { Overview } from '../types';

const REFRESH_MS = 5_000;

export function MissionControl() {
  const [overview, setOverview] = useState<Overview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [names, setNames] = useState<Record<string, string>>({});
  const lastRequest = useRef(0);

  const refresh = useCallback(async () => {
    const request = ++lastRequest.current;
    try {
      const next = await getOverview();
      if (request !== lastRequest.current) return; // chegou depois de uma foto mais nova
      setOverview(next);
      setError(null);
    } catch (err) {
      if (request === lastRequest.current) setError(errorText(err));
    }
  }, []);

  useEffect(() => {
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    // Só agenda a próxima quando a atual responde: um ops-control lento não acumula pedidos.
    const loop = async () => {
      await refresh();
      if (!stopped) timer = setTimeout(loop, REFRESH_MS);
    };
    void loop();
    const unsubscribe = subscribe(() => void refresh());
    getCatalog()
      .then((items) => {
        if (!stopped) setNames(Object.fromEntries(items.map((f) => [f.id, f.name])));
      })
      .catch(() => undefined); // sem o catálogo, a lista mostra o id da falha
    return () => {
      stopped = true;
      lastRequest.current++;
      clearTimeout(timer);
      unsubscribe();
    };
  }, [refresh]);

  if (!overview) {
    return error ? (
      <p className="error" role="alert">
        Não foi possível carregar o estado da operação: {error}
      </p>
    ) : (
      <p className="muted">Carregando…</p>
    );
  }

  const active = overview.components.filter((c) => c.status !== 'BLOCKED');
  const healthy = active.filter((c) => c.status === 'UP').length;
  const firing = overview.alerts.filter((a) => a.state === 'firing').length;

  return (
    <>
      {error && (
        <p className="error" role="alert">
          Sem resposta do ops-control desde {formatTime(overview.generatedAt)}. Os dados abaixo estão
          desatualizados.
        </p>
      )}
      {!overview.dockerAvailable && (
        <p className="warn" role="status">
          O Docker não respondeu: estado, CPU e memória dos containers indisponíveis.
        </p>
      )}
      {!overview.prometheusAvailable && (
        <p className="warn" role="status">
          O Prometheus não respondeu: tráfego, latência e alertas indisponíveis.
        </p>
      )}

      <div className="tiles">
        <Tile label="Componentes saudáveis" value={`${healthy} de ${active.length}`} />
        <Tile
          label="Alertas disparados"
          value={overview.prometheusAvailable ? String(firing) : '—'}
        />
        <Tile label="Falhas ativas" value={String(overview.incidents.length)} />
        <Tile label="Perfil" value={overview.profile === 'full' ? 'Completo' : 'Lite'} />
      </div>

      <section className="layer-group">
        <h2>Componentes</h2>
        <div className="fault-grid">
          {overview.components.map((c) => (
            <ComponentCard key={c.id} component={c} />
          ))}
        </div>
      </section>

      <section className="layer-group">
        <h2>Alertas ativos</h2>
        {overview.prometheusAvailable ? (
          <AlertList alerts={overview.alerts} />
        ) : (
          <p className="muted">Sem dados.</p>
        )}
      </section>

      <section className="layer-group">
        <h2>Falhas ativas</h2>
        {overview.incidents.length === 0 ? (
          <p className="muted">
            Nenhuma falha ativa. Injete uma no <a href="#/sandbox">Sandbox</a>.
          </p>
        ) : (
          <>
            <ul className="alerts" aria-label="Falhas ativas">
              {overview.incidents.map((f) => (
                <li key={f.id} className="alert">
                  <StatusPill state={f.state} />
                  <div>
                    <strong>
                      {f.faultId === 'custom-endpoint'
                        ? 'Falha por endpoint'
                        : (names[f.faultId] ?? f.faultId)}
                    </strong>
                    <p className="muted">desde {formatTime(f.startedAt)}</p>
                  </div>
                </li>
              ))}
            </ul>
            <p>
              <a href="#/chaos">Desligar no Chaos Center</a>
            </p>
          </>
        )}
      </section>
    </>
  );
}

function Tile({ label, value }: { label: string; value: string }) {
  return (
    <div className="tile">
      <span className="muted">{label}</span>
      <strong>{value}</strong>
    </div>
  );
}
