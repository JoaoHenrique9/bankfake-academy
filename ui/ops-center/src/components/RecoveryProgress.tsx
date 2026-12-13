import type { FaultState, RecoveryCheck } from '../types';

export function RecoveryProgress({
  state,
  checks,
}: {
  state: FaultState;
  checks: RecoveryCheck[];
}) {
  if (state === 'ACTIVE' || state === 'INJECTING') return null;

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
      // sem a marca "revert" a falha foi na injeção (nada ficou pendente); com ela, a reversão é que falhou
      message = checks.some((c) => c.name === 'revert')
        ? 'A correção falhou.'
        : 'A injeção falhou.';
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
