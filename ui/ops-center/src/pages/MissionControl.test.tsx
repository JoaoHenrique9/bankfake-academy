import { act, cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getCatalog, getOverview } from '../api';
import type { ActiveFault, FaultEventType, Overview, OverviewComponent } from '../types';
import { MissionControl } from './MissionControl';

let emit: (type: FaultEventType, fault: ActiveFault) => void;

vi.mock('../api', () => ({ getOverview: vi.fn(), getCatalog: vi.fn() }));
vi.mock('../events', () => ({
  subscribe: (handler: typeof emit) => {
    emit = handler;
    return () => undefined;
  },
}));

const component = (over: Partial<OverviewComponent>): OverviewComponent => ({
  id: 'redis',
  name: 'Redis',
  status: 'UP',
  reasons: [],
  cpuPercent: null,
  memoryMb: null,
  memoryLimitMb: null,
  rps: null,
  errorRatio: null,
  p99Ms: null,
  ...over,
});

const fault: ActiveFault = {
  id: 'f1',
  faultId: 'redis-down',
  params: {},
  startedAt: '2026-12-28T10:00:00Z',
  expiresAt: null,
  state: 'ACTIVE',
  recovery: { checks: [] },
};

const overview: Overview = {
  profile: 'lite',
  generatedAt: '2026-12-28T10:00:00Z',
  prometheusAvailable: true,
  dockerAvailable: true,
  components: [
    component({ status: 'DOWN', reasons: ['container parado (exited)'] }),
    component({ id: 'account-service', name: 'Account', rps: 12.34, errorRatio: 0.021, p99Ms: 1800, cpuPercent: 7, memoryMb: 410.4, memoryLimitMb: 448 }),
    component({ id: 'kafka', name: 'Kafka', status: 'BLOCKED', reasons: ['requer perfil completo'] }),
  ],
  alerts: [
    { name: 'CPUAlta', family: 'causa', severity: 'warning', state: 'pending', component: null, summary: 'CPU alta', activeAt: null },
  ],
  incidents: [fault],
};

describe('MissionControl', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.mocked(getOverview).mockResolvedValue(overview);
    vi.mocked(getCatalog).mockResolvedValue([{ id: 'redis-down', name: 'Redis fora do ar' }] as never);
  });

  afterEach(() => {
    cleanup();
    vi.useRealTimers();
    vi.clearAllMocks();
  });

  const settle = (ms = 0) => act(() => vi.advanceTimersByTimeAsync(ms));

  it('mostra estado, motivo e métricas; bloqueados não contam como saudáveis', async () => {
    render(<MissionControl />);
    await settle();

    expect(
      within(screen.getByRole('region', { name: 'Redis: Fora do ar' })).getByText('container parado (exited)'),
    ).toBeTruthy();
    const account = within(screen.getByRole('region', { name: 'Account: Saudável' }));
    for (const value of ['12,3/s', '2,1%', '1,8 s', '410 / 448 MiB']) {
      expect(account.getByText(value)).toBeTruthy();
    }
    expect(screen.getByRole('region', { name: 'Kafka: Bloqueado' })).toBeTruthy();
    expect(screen.getByText('1 de 2')).toBeTruthy();
    expect(screen.getByText('🟡 Pendente')).toBeTruthy();
    expect(screen.getByText('Redis fora do ar')).toBeTruthy();
  });

  it('mantém a última foto e avisa quando o ops-control para de responder', async () => {
    render(<MissionControl />);
    await settle();
    vi.mocked(getOverview).mockRejectedValue(new Error('Bad Gateway'));
    await settle(5_000);

    expect(screen.getByRole('alert').textContent).toContain('desatualizados');
    expect(screen.getByRole('region', { name: 'Redis: Fora do ar' })).toBeTruthy();

    vi.mocked(getOverview).mockResolvedValue(overview);
    await settle(5_000);
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('atualiza na hora quando chega um evento de falha', async () => {
    render(<MissionControl />);
    await settle();
    vi.mocked(getOverview).mockResolvedValue({ ...overview, incidents: [] });
    act(() => emit('fault.recovered', fault));
    await settle();

    expect(getOverview).toHaveBeenCalledTimes(2);
    expect(screen.queryByText('Redis fora do ar')).toBeNull();
  });

  it('sem Prometheus não afirma que não há alertas', async () => {
    vi.mocked(getOverview).mockResolvedValue({ ...overview, prometheusAvailable: false, alerts: [] });
    render(<MissionControl />);
    await settle();

    expect(screen.getByText(/O Prometheus não respondeu/)).toBeTruthy();
    expect(screen.queryByText('Nenhum alerta ativo.')).toBeNull();
  });
});
