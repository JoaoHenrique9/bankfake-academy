import type { FaultState, RecoveryCheck } from '../types';

export function RecoveryProgress({
  state,
  checks,
}: {
  state: FaultState;
  checks: RecoveryCheck[];
}) {
  if (state === 'ACTIVE') return null;

  let message: string;
  let tone = 'muted';
  switch (state) {
    case 'CORRECTING':
      message = 'Aplicando correção…';
      break;
    case 'RECOVERED':
      message = 'Sistema recuperado';
      tone = 'ok';
      break;
    case 'RECOVERY_TIMEOUT':
      message = 'Recuperação não confirmada no tempo esperado.';
      tone = 'error';
      break;
    case 'FAILED':
      message = 'A correção falhou.';
      tone = 'error';
      break;
  }

  return (
    <div className="recovery">
      <p className={tone}>{message}</p>
      {checks.length > 0 && (
        <ul className="recovery-checks">
          {checks.map((check) => (
            <li key={check.name}>
              {check.name}: {check.value} ({check.ok ? 'ok' : 'pendente'})
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
