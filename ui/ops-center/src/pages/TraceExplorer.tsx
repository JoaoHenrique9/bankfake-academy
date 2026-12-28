import { type FormEvent, useState } from 'react';
import { exploreUrl, isTraceId, type TraceFilter, traceQuery } from '../grafana';
import { usePortal } from '../usePortal';

const RANGES = [
  { from: 'now-15m', label: 'Últimos 15 minutos' },
  { from: 'now-1h', label: 'Última hora' },
  { from: 'now-6h', label: 'Últimas 6 horas' },
  { from: 'now-24h', label: 'Últimas 24 horas' },
];

const ANY: TraceFilter = { service: '', onlyErrors: false, minDurationMs: null, httpStatus: null };

const SHORTCUTS: { label: string; filter: TraceFilter }[] = [
  { label: 'Traces com erro', filter: { ...ANY, onlyErrors: true } },
  { label: 'Mais lentos que 1 s', filter: { ...ANY, minDurationMs: 1000 } },
  {
    label: 'Transferências com erro',
    filter: { ...ANY, service: 'transfer-service', onlyErrors: true },
  },
];

function toNumber(text: string): number | null {
  return text.trim() === '' ? null : Number(text);
}

export function TraceExplorer() {
  const { portal, error } = usePortal();
  const [traceId, setTraceId] = useState('');
  const [traceIdError, setTraceIdError] = useState(false);
  const [service, setService] = useState('');
  const [onlyErrors, setOnlyErrors] = useState(false);
  const [minDuration, setMinDuration] = useState('');
  const [httpStatus, setHttpStatus] = useState('');
  const [from, setFrom] = useState('now-1h');

  if (error) {
    return (
      <p className="error" role="alert">
        Não foi possível carregar o endereço do Grafana: {error}
      </p>
    );
  }
  if (!portal) return <p className="muted">Carregando…</p>;

  const open = (query: string, range: string) =>
    window.open(exploreUrl(portal.grafanaUrl, query, range), '_blank', 'noopener');

  const openTrace = (event: FormEvent) => {
    event.preventDefault();
    const id = traceId.trim();
    setTraceIdError(!isTraceId(id));
    if (isTraceId(id)) open(id, 'now-24h');
  };

  const query = traceQuery({
    service,
    onlyErrors,
    minDurationMs: toNumber(minDuration),
    httpStatus: toNumber(httpStatus),
  });

  const search = (event: FormEvent) => {
    event.preventDefault();
    open(query, from);
  };

  return (
    <>
      <p className="muted">A busca abre no Grafana Explore, com o Tempo, em outra aba.</p>

      <section className="layer-group">
        <h2>Abrir um trace</h2>
        <form className="inline-form" onSubmit={openTrace}>
          <div className="field grow">
            <label htmlFor="trace-id">Trace ID</label>
            <input
              id="trace-id"
              value={traceId}
              placeholder="ex.: 4bf92f3577b34da6a3ce929d0e0e4736"
              aria-invalid={traceIdError}
              aria-describedby={traceIdError ? 'trace-id-error' : undefined}
              onChange={(e) => {
                setTraceId(e.target.value);
                setTraceIdError(false);
              }}
            />
          </div>
          <button type="submit">Abrir trace</button>
        </form>
        {traceIdError && (
          <p className="error" id="trace-id-error" role="alert">
            O trace ID tem até 32 caracteres, só com números e letras de a até f. Ele aparece no campo
            traceId dos logs.
          </p>
        )}
      </section>

      <section className="layer-group">
        <h2>Buscar traces</h2>
        <form className="endpoint-form" onSubmit={search}>
          <div className="field">
            <label htmlFor="trace-service">Serviço</label>
            <select id="trace-service" value={service} onChange={(e) => setService(e.target.value)}>
              <option value="">Todos</option>
              {portal.services
                .filter((s) => s.available)
                .map((s) => (
                  <option key={s.id} value={s.id}>
                    {s.name}
                  </option>
                ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="trace-duration">Duração mínima (ms)</label>
            <input
              id="trace-duration"
              type="number"
              min={0}
              step={1}
              value={minDuration}
              onChange={(e) => setMinDuration(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="trace-status">Status HTTP</label>
            <input
              id="trace-status"
              type="number"
              min={100}
              max={599}
              step={1}
              value={httpStatus}
              onChange={(e) => setHttpStatus(e.target.value)}
            />
          </div>
          <div className="field">
            <label htmlFor="trace-range">Período</label>
            <select id="trace-range" value={from} onChange={(e) => setFrom(e.target.value)}>
              {RANGES.map((r) => (
                <option key={r.from} value={r.from}>
                  {r.label}
                </option>
              ))}
            </select>
          </div>
          <label className="check-option full-row">
            <input
              type="checkbox"
              checked={onlyErrors}
              onChange={(e) => setOnlyErrors(e.target.checked)}
            />
            Só traces com erro
          </label>
          <p className="full-row muted">
            TraceQL: <code>{query}</code>
          </p>
          <button type="submit">Buscar no Grafana</button>
        </form>
      </section>

      <section className="layer-group">
        <h2>Atalhos</h2>
        <p className="links">
          {SHORTCUTS.map((s) => (
            <a
              key={s.label}
              href={exploreUrl(portal.grafanaUrl, traceQuery(s.filter), 'now-1h')}
              target="_blank"
              rel="noreferrer"
            >
              {s.label}
            </a>
          ))}
        </p>
      </section>
    </>
  );
}
