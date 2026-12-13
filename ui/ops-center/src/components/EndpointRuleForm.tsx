import { useId, useState, type FormEvent } from 'react';
import type { Direction, EndpointRule, RuleType } from '../types';

// Serviços com o chaos-agent. Só o transfer-service tem clientes de saída.
export const RULE_SERVICES = [
  'account-service',
  'transfer-service',
  'fraud-service',
  'statement-service',
  'notification-service',
];
const OUTBOUND_SERVICE = 'transfer-service';
const OUTBOUND_CLIENTS = ['account', 'fraud', 'externalBank'];

const RULE_TYPES: { value: RuleType; label: string }[] = [
  { value: 'STATUS', label: 'Status HTTP' },
  { value: 'LATENCY', label: 'Latência' },
  { value: 'TIMEOUT', label: 'Timeout' },
  { value: 'EXCEPTION', label: 'Exceção' },
  { value: 'SLOW_BODY', label: 'Corpo lento' },
];

export type EndpointRuleSubmitter = (
  service: string,
  rule: EndpointRule,
  durationSeconds?: number,
) => Promise<void>;

interface FormState {
  service: string;
  direction: Direction;
  method: string;
  target: string;
  type: RuleType;
  percent: string;
  status: string;
  latencyMs: string;
  jitterMs: string;
  duration: string;
}

const INITIAL_STATE: FormState = {
  service: 'account-service',
  direction: 'INBOUND',
  method: '',
  target: '',
  type: 'STATUS',
  percent: '100',
  status: '500',
  latencyMs: '0',
  jitterMs: '0',
  duration: '',
};

type BuildResult =
  | { error: string }
  | { service: string; rule: EndpointRule; durationSeconds?: number };

function toInteger(value: string): number | null {
  const trimmed = value.trim();
  if (trimmed === '') return null;
  const parsed = Number(trimmed);
  return Number.isInteger(parsed) ? parsed : null;
}

// Converte o formulário no par (service, rule, duração) que o ops-control espera.
export function buildEndpointRule(form: FormState): BuildResult {
  const target = form.target.trim();
  if (target === '') {
    return {
      error:
        form.direction === 'INBOUND'
          ? 'Informe a rota (padrão Ant, por exemplo /accounts/**).'
          : 'Escolha o cliente de saída.',
    };
  }
  if (form.direction === 'OUTBOUND' && form.service !== OUTBOUND_SERVICE) {
    return { error: 'Chamadas de saída existem só no transfer-service.' };
  }

  const percent = toInteger(form.percent);
  if (percent === null || percent < 0 || percent > 100) {
    return { error: 'O percentual deve ser um inteiro entre 0 e 100.' };
  }
  const status = toInteger(form.status);
  if (status === null) {
    return { error: 'O status HTTP deve ser um número inteiro.' };
  }
  const latencyMs = toInteger(form.latencyMs);
  if (latencyMs === null || latencyMs < 0) {
    return { error: 'A latência deve ser um número inteiro maior ou igual a zero.' };
  }
  const jitterMs = toInteger(form.jitterMs);
  if (jitterMs === null || jitterMs < 0) {
    return { error: 'O jitter deve ser um número inteiro maior ou igual a zero.' };
  }

  let durationSeconds: number | undefined;
  if (form.duration.trim() !== '') {
    const parsed = toInteger(form.duration);
    if (parsed === null || parsed <= 0) {
      return { error: 'A duração deve ser um número de segundos maior que zero.' };
    }
    durationSeconds = parsed;
  }

  const method = form.method.trim();
  return {
    service: form.service,
    rule: {
      direction: form.direction,
      method: method === '' ? null : method.toUpperCase(),
      target,
      type: form.type,
      percent,
      status,
      latencyMs,
      jitterMs,
    },
    durationSeconds,
  };
}

export function EndpointRuleForm({ onSubmit }: { onSubmit: EndpointRuleSubmitter }) {
  const [form, setForm] = useState<FormState>(INITIAL_STATE);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const baseId = useId();
  const field = (name: string) => `${baseId}-${name}`;
  const isOutbound = form.direction === 'OUTBOUND';

  const update = <K extends keyof FormState>(key: K, value: FormState[K]) =>
    setForm((prev) => ({ ...prev, [key]: value }));

  const changeDirection = (direction: Direction) =>
    setForm((prev) =>
      direction === 'OUTBOUND'
        ? { ...prev, direction, service: OUTBOUND_SERVICE, target: OUTBOUND_CLIENTS[0] }
        : { ...prev, direction, target: '' },
    );

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const built = buildEndpointRule(form);
    if ('error' in built) {
      setError(built.error);
      return;
    }
    setError(null);
    setPending(true);
    try {
      await onSubmit(built.service, built.rule, built.durationSeconds);
    } finally {
      setPending(false);
    }
  };

  return (
    <form className="endpoint-form" onSubmit={handleSubmit}>
      <div className="field">
        <label htmlFor={field('service')}>Serviço</label>
        <select
          id={field('service')}
          value={form.service}
          disabled={isOutbound}
          onChange={(event) => update('service', event.target.value)}
        >
          {RULE_SERVICES.map((s) => (
            <option key={s} value={s}>
              {s}
            </option>
          ))}
        </select>
      </div>
      <div className="field">
        <label htmlFor={field('direction')}>Direção</label>
        <select
          id={field('direction')}
          value={form.direction}
          onChange={(event) => changeDirection(event.target.value as Direction)}
        >
          <option value="INBOUND">Entrada</option>
          <option value="OUTBOUND">Saída</option>
        </select>
      </div>
      <div className="field">
        <label htmlFor={field('method')}>Método (vazio = qualquer)</label>
        <input
          id={field('method')}
          value={form.method}
          placeholder="qualquer"
          onChange={(event) => update('method', event.target.value)}
        />
      </div>
      <div className="field">
        {isOutbound ? (
          <>
            <label htmlFor={field('target')}>Cliente</label>
            <select
              id={field('target')}
              value={form.target}
              onChange={(event) => update('target', event.target.value)}
            >
              {OUTBOUND_CLIENTS.map((c) => (
                <option key={c} value={c}>
                  {c}
                </option>
              ))}
            </select>
          </>
        ) : (
          <>
            <label htmlFor={field('target')}>Rota (padrão Ant)</label>
            <input
              id={field('target')}
              value={form.target}
              placeholder="/accounts/**"
              onChange={(event) => update('target', event.target.value)}
            />
          </>
        )}
      </div>
      <div className="field">
        <label htmlFor={field('type')}>Tipo</label>
        <select
          id={field('type')}
          value={form.type}
          onChange={(event) => update('type', event.target.value as RuleType)}
        >
          {RULE_TYPES.map((t) => (
            <option key={t.value} value={t.value}>
              {t.label}
            </option>
          ))}
        </select>
      </div>
      <div className="field">
        <label htmlFor={field('percent')}>Percentual (%)</label>
        <input
          id={field('percent')}
          type="number"
          min={0}
          max={100}
          value={form.percent}
          onChange={(event) => update('percent', event.target.value)}
        />
      </div>
      <div className="field">
        <label htmlFor={field('status')}>Status HTTP</label>
        <input
          id={field('status')}
          type="number"
          value={form.status}
          onChange={(event) => update('status', event.target.value)}
        />
      </div>
      <div className="field">
        <label htmlFor={field('latency')}>Latência (ms)</label>
        <input
          id={field('latency')}
          type="number"
          min={0}
          value={form.latencyMs}
          onChange={(event) => update('latencyMs', event.target.value)}
        />
      </div>
      <div className="field">
        <label htmlFor={field('jitter')}>Jitter (ms)</label>
        <input
          id={field('jitter')}
          type="number"
          min={0}
          value={form.jitterMs}
          onChange={(event) => update('jitterMs', event.target.value)}
        />
      </div>
      <div className="field">
        <label htmlFor={field('duration')}>Duração (s, vazio = até desligar)</label>
        <input
          id={field('duration')}
          type="number"
          min={1}
          value={form.duration}
          onChange={(event) => update('duration', event.target.value)}
        />
      </div>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      <button type="submit" disabled={pending}>
        Criar regra
      </button>
    </form>
  );
}
