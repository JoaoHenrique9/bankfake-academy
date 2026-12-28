const NONE = '—';

const number = (digits: number) =>
  new Intl.NumberFormat('pt-BR', { minimumFractionDigits: digits, maximumFractionDigits: digits });

const integer = number(0);
const oneDecimal = number(1);

export function errorText(error: unknown): string {
  return error instanceof Error ? error.message : 'Erro inesperado.';
}

export function formatCount(value: number): string {
  return integer.format(value);
}

export function formatDecimal(value: number | null): string {
  return value === null ? NONE : oneDecimal.format(value);
}

export function formatPercent(ratio: number | null): string {
  return ratio === null ? NONE : `${oneDecimal.format(ratio * 100)}%`;
}

export function formatMs(ms: number | null): string {
  if (ms === null) return NONE;
  return ms >= 1000 ? `${oneDecimal.format(ms / 1000)} s` : `${integer.format(ms)} ms`;
}

export function formatTime(iso: string): string {
  return new Date(iso).toLocaleTimeString('pt-BR');
}

// 75 -> "1:15"
export function formatClock(seconds: number): string {
  const whole = Math.max(0, Math.round(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, '0')}`;
}
