import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getLoad, getPortal, startLoad, stopLoad } from '../api';
import { niceStep } from '../components/LineChart';
import type { LoadStatus, LoadTick, Profile } from '../types';
import { LoadGenerator, mergeLoad } from './LoadGenerator';

let emitLoad: (status: LoadStatus) => void;

vi.mock('../api', () => ({
  getLoad: vi.fn(),
  getPortal: vi.fn(),
  startLoad: vi.fn(),
  stopLoad: vi.fn(),
}));
vi.mock('../events', () => ({
  subscribe: (_onEvent: unknown, onLoad: typeof emitLoad) => {
    emitLoad = onLoad;
    return () => undefined;
  },
}));

const tick = (second: number): LoadTick => ({
  second,
  targetRps: 20,
  achievedRps: 19,
  errorRps: 0,
  inFlight: 1,
  p50Ms: 12,
  p95Ms: 30,
  p99Ms: null,
});

const status = (over: Partial<LoadStatus>): LoadStatus => ({
  id: 'l1',
  state: 'RUNNING',
  config: {
    pattern: 'CONSTANT',
    rps: 20,
    peakRps: 60,
    users: 20,
    durationSeconds: 120,
    mix: { balance: 70, transfer: 30, interbank: 0, statement: 0, notification: 0 },
    baseLatencyMs: 0,
    baseErrorPercent: 0,
    businessErrorPercent: 5,
  },
  startedAt: '2026-12-28T10:00:00Z',
  endsAt: '2026-12-28T10:02:00Z',
  totals: { sent: 40, dropped: 0, byStatus: { '200': 38, '404': 2 }, p50Ms: 12, p95Ms: 30, p99Ms: 55 },
  series: [],
  ...over,
});

const seconds = (load: LoadStatus) => load.series.map((t) => t.second);
const profile = (value: Profile) =>
  vi.mocked(getPortal).mockResolvedValue({ profile: value, grafanaUrl: '', services: [] });

describe('LoadGenerator', () => {
  beforeEach(() => {
    profile('full');
    vi.mocked(getLoad).mockResolvedValue(undefined);
    vi.mocked(startLoad).mockResolvedValue(status({}));
    vi.mocked(stopLoad).mockResolvedValue(undefined);
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('envia o corpo do contrato, com um endpoint só depois de "Só este"', async () => {
    const user = userEvent.setup();
    render(<LoadGenerator />);

    await user.selectOptions(screen.getByLabelText('Perfil'), 'BURST');
    const rps = screen.getByLabelText('Requisições por segundo');
    await user.clear(rps);
    await user.type(rps, '40');
    await user.click(screen.getByRole('button', { name: 'Inundar só Transferência' }));
    await user.click(screen.getByRole('button', { name: 'Iniciar carga' }));

    expect(startLoad).toHaveBeenCalledWith({
      pattern: 'BURST',
      rps: 40,
      peakRps: 60,
      users: 20,
      durationSeconds: 120,
      mix: { balance: 0, transfer: 100, interbank: 0, statement: 0, notification: 0 },
      baseLatencyMs: 0,
      baseErrorPercent: 0,
      businessErrorPercent: 5,
    });
    expect(await screen.findByText(/Em execução/)).toBeTruthy();
    expect((screen.getByRole('button', { name: 'Iniciar carga' }) as HTMLButtonElement).disabled).toBe(true);
  });

  it('continua o gráfico ao recarregar a página e para a carga', async () => {
    const user = userEvent.setup();
    vi.mocked(getLoad).mockResolvedValue(status({ series: [tick(1), tick(2)] }));
    render(<LoadGenerator />);
    await screen.findByText(/0:02 de 2:00/);

    act(() => emitLoad(status({ series: [tick(3)] })));
    expect(screen.getByText(/0:03 de 2:00/)).toBeTruthy();
    const table = screen.getAllByRole('table', { hidden: true })[0];
    expect(within(table).getAllByRole('row', { hidden: true })).toHaveLength(4); // cabeçalho + 3 pontos

    await user.click(screen.getByRole('button', { name: 'Parar carga' }));
    expect(stopLoad).toHaveBeenCalled();
    act(() => emitLoad(status({ state: 'STOPPED', series: [tick(3)] })));
    expect(screen.getByText(/^Parada/)).toBeTruthy();
  });

  it('bloqueia no lite os endpoints que não existem', async () => {
    profile('lite');
    render(<LoadGenerator />);

    await waitFor(() => expect(screen.getAllByText('requer perfil completo')).toHaveLength(3));
    expect((screen.getByLabelText('Extrato') as HTMLInputElement).disabled).toBe(true);
    expect((screen.getByLabelText('Transferência') as HTMLInputElement).disabled).toBe(false);
  });

  it('avisa que o erro de base impede a recuperação verificada', async () => {
    const user = userEvent.setup();
    render(<LoadGenerator />);
    expect(screen.queryByText(/menos de 1%/)).toBeNull();
    await user.type(screen.getByLabelText('Erros 500 de base (%)'), '5');
    expect(screen.getByText(/menos de 1%/)).toBeTruthy();
  });

  it('mostra o erro do servidor quando a carga não começa', async () => {
    const user = userEvent.setup();
    vi.mocked(startLoad).mockRejectedValue(new Error('já existe uma carga em execução'));
    render(<LoadGenerator />);
    await user.click(screen.getByRole('button', { name: 'Iniciar carga' }));
    expect((await screen.findByRole('alert')).textContent).toContain('já existe uma carga');
  });
});

describe('mergeLoad', () => {
  it('não repete segundos e troca de carga quando o id muda', () => {
    const current = status({ series: [tick(1), tick(2)] });
    expect(seconds(mergeLoad(current, status({ series: [tick(2), tick(3)] })))).toEqual([1, 2, 3]);
    expect(seconds(mergeLoad(current, status({ id: 'l2', series: [tick(1)] })))).toEqual([1]);
  });

  it('uma resposta atrasada não reabre uma carga encerrada', () => {
    const ended = status({ state: 'FINISHED', series: [tick(2)] });
    expect(mergeLoad(ended, status({ series: [tick(1)] })).state).toBe('FINISHED');
  });
});

it('niceStep arredonda para 1, 2 ou 5', () => {
  expect([0, 4, 7, 60, 201].map(niceStep)).toEqual([0.5, 1, 2, 20, 100]);
});
