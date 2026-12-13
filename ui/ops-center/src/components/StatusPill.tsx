import type { FaultState } from '../types';

const LABELS: Record<FaultState, string> = {
  INJECTING: 'Aplicando',
  ACTIVE: 'Ativa',
  CORRECTING: 'Corrigindo',
  RECOVERED: 'Recuperada',
  RECOVERY_TIMEOUT: 'Timeout de recuperação',
  FAILED: 'Falhou',
};

export function StatusPill({ state }: { state: FaultState }) {
  return <span className={`pill pill-${state.toLowerCase()}`}>{LABELS[state]}</span>;
}
