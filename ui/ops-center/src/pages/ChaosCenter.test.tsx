import { act, cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { correctAll, getActive, getCatalog } from '../api';
import { subscribe } from '../events';
import type { ActiveFault, FaultDescriptor, FaultEventType } from '../types';
import { ChaosCenter } from './ChaosCenter';

vi.mock('../api', () => ({
  getCatalog: vi.fn(),
  getActive: vi.fn(),
  inject: vi.fn(),
  correct: vi.fn(),
  correctAll: vi.fn(),
}));

vi.mock('../events', () => ({
  subscribe: vi.fn(),
}));

const httpFault: FaultDescriptor = {
  id: 'http-500',
  name: 'HTTP 500',
  description: 'Respostas 500 no transfer-service.',
  layer: 'ENDPOINT',
  minProfile: 'lite',
  available: true,
  unavailableReason: null,
  params: [{ name: 'percent', label: 'Percentual', default: '30' }],
};

const activeHttp: ActiveFault = {
  id: 'a1',
  faultId: 'http-500',
  params: { percent: '30' },
  startedAt: '2026-12-13T10:00:00Z',
  expiresAt: null,
  state: 'CORRECTING',
  recovery: { checks: [{ name: 'containers', ok: true, value: 'healthy' }] },
};

describe('ChaosCenter', () => {
  let onEvent: (type: FaultEventType, fault: ActiveFault) => void;

  beforeEach(() => {
    vi.mocked(getCatalog).mockResolvedValue([httpFault]);
    vi.mocked(getActive).mockResolvedValue([activeHttp]);
    vi.mocked(correctAll).mockResolvedValue(undefined);
    vi.mocked(subscribe).mockImplementation((callback) => {
      onEvent = callback;
      return () => {};
    });
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('muda a linha para "Sistema recuperado" quando chega fault.recovered', async () => {
    render(<ChaosCenter />);
    const list = await screen.findByRole('list', { name: 'Falhas ativas' });
    const row = within(list).getByText('HTTP 500').closest('li') as HTMLElement;
    expect(within(row).getByText('Aplicando correção…')).toBeTruthy();

    act(() => {
      onEvent('fault.recovered', { ...activeHttp, state: 'RECOVERED' });
    });

    expect(await within(row).findByText('Sistema recuperado')).toBeTruthy();
  });

  it('mostra "Aplicando" sem mensagem de correção, esconde parâmetros reservados e trata falha de injeção', async () => {
    vi.mocked(getActive).mockResolvedValue([
      { ...activeHttp, state: 'INJECTING', params: { percent: '30', _durationSeconds: '60' }, recovery: { checks: [] } },
    ]);
    render(<ChaosCenter />);
    const list = await screen.findByRole('list', { name: 'Falhas ativas' });
    const row = within(list).getByText('HTTP 500').closest('li') as HTMLElement;
    expect(within(row).getByText('Aplicando')).toBeTruthy();
    expect(within(row).queryByText('Aplicando correção…')).toBeNull();
    expect(row.textContent).toContain('percent=30');
    expect(row.textContent).not.toContain('_durationSeconds');

    act(() => {
      onEvent('fault.failed', { ...activeHttp, state: 'FAILED', recovery: { checks: [] } });
    });
    expect(await within(row).findByText('A injeção falhou.')).toBeTruthy();

    act(() => {
      onEvent('fault.failed', {
        ...activeHttp,
        state: 'FAILED',
        recovery: { checks: [{ name: 'revert', ok: false, value: 'docker indisponível' }] },
      });
    });
    expect(await within(row).findByText('A correção falhou.')).toBeTruthy();
  });

  it('"Desligar todas" chama correctAll', async () => {
    const user = userEvent.setup();
    render(<ChaosCenter />);
    await screen.findByRole('list', { name: 'Falhas ativas' });

    await user.click(screen.getByRole('button', { name: 'Desligar todas' }));

    expect(correctAll).toHaveBeenCalledTimes(1);
  });
});
