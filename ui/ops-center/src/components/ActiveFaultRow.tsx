import { useEffect, useState } from 'react';
import type { ActiveFault } from '../types';
import { RecoveryProgress } from './RecoveryProgress';
import { StatusPill } from './StatusPill';

function useNow(intervalMs: number): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(timer);
  }, [intervalMs]);
  return now;
}

function remainingText(expiresAt: string | null, now: number): string {
  if (expiresAt === null) return 'Até desligar';
  const remainingMs = new Date(expiresAt).getTime() - now;
  if (remainingMs <= 0) return 'Expirando…';
  const totalSeconds = Math.ceil(remainingMs / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const seconds = String(totalSeconds % 60).padStart(2, '0');
  return `Expira em ${String(minutes).padStart(2, '0')}:${seconds}`;
}

export function ActiveFaultRow({
  fault,
  name,
  onCorrect,
}: {
  fault: ActiveFault;
  name: string;
  onCorrect: (activeId: string) => void;
}) {
  const now = useNow(1000);
  // chaves com "_" são reservadas ao ops-control (ex.: _durationSeconds)
  const params = Object.entries(fault.params)
    .filter(([key]) => !key.startsWith('_'))
    .map(([key, value]) => `${key}=${value}`)
    .join(', ');

  return (
    <li className="active-fault-row">
      <div className="row-head">
        <strong>{name}</strong>
        <StatusPill state={fault.state} />
        <span className="muted">{remainingText(fault.expiresAt, now)}</span>
        <button
          type="button"
          onClick={() => onCorrect(fault.id)}
          disabled={fault.state === 'RECOVERED' || fault.state === 'RECOVERY_TIMEOUT'}
        >
          Desligar
        </button>
      </div>
      {params && <p className="muted">{params}</p>}
      <RecoveryProgress state={fault.state} checks={fault.recovery.checks} />
    </li>
  );
}
