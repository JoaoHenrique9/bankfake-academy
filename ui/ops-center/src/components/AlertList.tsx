import { formatTime } from '../format';
import type { OverviewAlert } from '../types';

const FAMILIES: Record<string, string> = { sintoma: 'Sintoma', causa: 'Causa' };

export function AlertList({ alerts }: { alerts: OverviewAlert[] }) {
  if (alerts.length === 0) return <p className="muted">Nenhum alerta ativo.</p>;
  return (
    <ul className="alerts" aria-label="Alertas ativos">
      {alerts.map((a) => (
        <li
          key={`${a.name}|${a.component}|${a.summary}`}
          className={a.state === 'firing' ? 'alert alert-firing' : 'alert'}
        >
          <span className="pill">{a.state === 'firing' ? '🔴 Disparado' : '🟡 Pendente'}</span>
          <div>
            <strong>{a.summary || a.name}</strong>
            <p className="muted">
              {[
                a.name,
                a.family && (FAMILIES[a.family] ?? a.family),
                a.severity,
                a.activeAt && `desde ${formatTime(a.activeAt)}`,
              ]
                .filter(Boolean)
                .join(' · ')}
            </p>
          </div>
        </li>
      ))}
    </ul>
  );
}
