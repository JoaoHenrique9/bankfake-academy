import { formatCount, formatDecimal, formatMs, formatPercent } from '../format';
import type { ComponentStatus, OverviewComponent } from '../types';

const STATUS: Record<ComponentStatus, { icon: string; label: string }> = {
  UP: { icon: '✅', label: 'Saudável' },
  DEGRADED: { icon: '⚠️', label: 'Degradado' },
  DOWN: { icon: '❌', label: 'Fora do ar' },
  UNKNOWN: { icon: '❔', label: 'Sem dados' },
  BLOCKED: { icon: '🔒', label: 'Bloqueado' },
};

export function ComponentCard({ component: c }: { component: OverviewComponent }) {
  const { icon, label } = STATUS[c.status];
  const metrics: [string, string][] = [];
  if (c.cpuPercent !== null) metrics.push(['CPU', `${formatDecimal(c.cpuPercent)}%`]);
  if (c.memoryMb !== null && c.memoryLimitMb !== null) {
    metrics.push(['Memória', `${formatCount(c.memoryMb)} / ${formatCount(c.memoryLimitMb)} MiB`]);
  }
  if (c.rps !== null) metrics.push(['Requisições', `${formatDecimal(c.rps)}/s`]);
  if (c.errorRatio !== null) metrics.push(['Erros 5xx', formatPercent(c.errorRatio)]);
  if (c.p99Ms !== null) metrics.push(['p99', formatMs(c.p99Ms)]);

  return (
    <section
      className={`component-card component-${c.status.toLowerCase()}`}
      aria-label={`${c.name}: ${label}`}
    >
      <div className="component-head">
        <h3>{c.name}</h3>
        <span className="component-status">
          <span aria-hidden="true">{icon}</span> {label}
        </span>
      </div>
      {c.reasons.length > 0 && <p className="component-reasons">{c.reasons.join(' · ')}</p>}
      {metrics.length > 0 && (
        <dl className="metrics">
          {metrics.map(([name, value]) => (
            <div key={name}>
              <dt>{name}</dt>
              <dd>{value}</dd>
            </div>
          ))}
        </dl>
      )}
    </section>
  );
}
