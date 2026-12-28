import { type FormEvent, useState } from 'react';
import type { LoadConfig, LoadMix, LoadOperation, LoadPattern, Profile } from '../types';

export const OPERATIONS: { id: LoadOperation; label: string; fullOnly: boolean }[] = [
  { id: 'balance', label: 'Consulta de saldo', fullOnly: false },
  { id: 'transfer', label: 'Transferência', fullOnly: false },
  { id: 'interbank', label: 'Transferência interbancária', fullOnly: true },
  { id: 'statement', label: 'Extrato', fullOnly: true },
  { id: 'notification', label: 'Notificações', fullOnly: true },
];

const PATTERNS: { id: LoadPattern; label: string; hint: string }[] = [
  { id: 'CONSTANT', label: 'Constante', hint: 'O mesmo ritmo do início ao fim.' },
  { id: 'RAMP', label: 'Rampa', hint: 'Sobe aos poucos do ritmo inicial até o pico.' },
  { id: 'BURST', label: 'Pico', hint: 'Ritmo normal, com 10 s no pico a cada 30 s.' },
];

const NO_MIX: LoadMix = { balance: 0, transfer: 0, interbank: 0, statement: 0, notification: 0 };

const DEFAULTS: LoadConfig = {
  pattern: 'CONSTANT',
  rps: 20,
  peakRps: 60,
  users: 20,
  durationSeconds: 120,
  mix: { ...NO_MIX, balance: 70, transfer: 30 },
  baseLatencyMs: 0,
  baseErrorPercent: 0,
  businessErrorPercent: 5,
};

export function LoadForm({
  profile,
  busy,
  onStart,
}: {
  profile: Profile | null;
  busy: boolean;
  onStart: (config: LoadConfig) => void;
}) {
  const [config, setConfig] = useState(DEFAULTS);
  const set = (patch: Partial<LoadConfig>) => setConfig((prev) => ({ ...prev, ...patch }));

  const locked = (operation: { fullOnly: boolean }) => operation.fullOnly && profile === 'lite';
  const total = Object.values(config.mix).reduce((sum, weight) => sum + weight, 0);
  const hasPeak = config.pattern !== 'CONSTANT';

  const submit = (event: FormEvent) => {
    event.preventDefault();
    onStart(config);
  };

  const field = (
    name: 'rps' | 'peakRps' | 'users' | 'durationSeconds' | 'baseLatencyMs' | 'baseErrorPercent' | 'businessErrorPercent',
    label: string,
    min: number,
    max: number,
  ) => (
    <NumberField label={label} min={min} max={max} value={config[name]} onChange={(v) => set({ [name]: v })} />
  );

  return (
    <form className="endpoint-form" aria-label="Configurar carga" onSubmit={submit}>
      <div className="field">
        <label htmlFor="load-pattern">Perfil</label>
        <select
          id="load-pattern"
          value={config.pattern}
          onChange={(e) => set({ pattern: e.target.value as LoadPattern })}
        >
          {PATTERNS.map((p) => (
            <option key={p.id} value={p.id}>
              {p.label}
            </option>
          ))}
        </select>
      </div>
      {field('rps', 'Requisições por segundo', 1, 200)}
      {hasPeak && field('peakRps', 'Pico (req/s)', config.rps, 300)}
      {field('users', 'Usuários simulados', 1, 200)}
      {field('durationSeconds', 'Duração (s)', 10, 3600)}
      <p className="full-row muted">
        {PATTERNS.find((p) => p.id === config.pattern)?.hint} Cada usuário faz uma requisição por vez.
      </p>

      <fieldset className="full-row">
        <legend>Endpoints (peso de cada um)</legend>
        <div className="mix">
          {OPERATIONS.map((o) => (
            <div key={o.id} className="mix-row">
              <NumberField
                label={o.label}
                min={0}
                max={100}
                value={config.mix[o.id]}
                disabled={locked(o)}
                onChange={(v) => set({ mix: { ...config.mix, [o.id]: v } })}
              />
              {locked(o) ? (
                <span className="fault-unavailable">requer perfil completo</span>
              ) : (
                <button
                  type="button"
                  aria-label={`Inundar só ${o.label}`}
                  onClick={() => set({ mix: { ...NO_MIX, [o.id]: 100 } })}
                >
                  Só este
                </button>
              )}
              <span className="muted">
                {total > 0 ? Math.round((config.mix[o.id] / total) * 100) : 0}% do tráfego
              </span>
            </div>
          ))}
        </div>
        {total === 0 && <p className="error">Dê peso a pelo menos um endpoint.</p>}
      </fieldset>

      {field('businessErrorPercent', 'Erros de negócio 4xx (%)', 0, 50)}
      {field('baseLatencyMs', 'Latência de base (ms)', 0, 5000)}
      {field('baseErrorPercent', 'Erros 500 de base (%)', 0, 50)}
      <p className="full-row muted">
        Erros de negócio são conta inexistente (404) e saldo insuficiente (422): não indicam falha do
        sistema. A latência e os erros 500 de base são aplicados nos próprios serviços enquanto a carga
        roda.
      </p>
      {config.baseErrorPercent >= 1 && (
        <p className="full-row warn" role="status">
          Com erros 500 de base, uma falha corrigida durante a carga pode não ser dada como recuperada: a
          verificação exige menos de 1% de erros 5xx.
        </p>
      )}
      <button type="submit" disabled={busy || total === 0}>
        Iniciar carga
      </button>
    </form>
  );
}

function NumberField({
  label,
  min,
  max,
  value,
  disabled,
  onChange,
}: {
  label: string;
  min: number;
  max: number;
  value: number;
  disabled?: boolean;
  onChange: (value: number) => void;
}) {
  // O texto fica separado do número para o campo poder ficar vazio enquanto a pessoa digita.
  const [text, setText] = useState(String(value));
  const shown = text !== '' && Number(text) !== value ? String(value) : text;
  return (
    <label className="field">
      <span>{label}</span>
      <input
        type="number"
        required
        step={1}
        min={min}
        max={max}
        value={shown}
        disabled={disabled}
        onChange={(e) => {
          setText(e.target.value);
          if (e.target.value !== '') onChange(Number(e.target.value));
        }}
        onBlur={() => setText(String(value))}
      />
    </label>
  );
}
