import { cleanup, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { getPortal } from '../api';
import { TraceExplorer } from './TraceExplorer';

vi.mock('../api', () => ({ getPortal: vi.fn() }));

const openedQuery = (call: unknown[]) =>
  JSON.parse(new URL(call[0] as string).searchParams.get('panes') as string).trace.queries[0].query;

describe('TraceExplorer', () => {
  const open = vi.fn();

  beforeEach(() => {
    vi.stubGlobal('open', open);
    vi.mocked(getPortal).mockResolvedValue({
      profile: 'full',
      grafanaUrl: 'http://localhost:3000',
      services: [{ id: 'transfer-service', name: 'Transfer', available: true } as never],
    });
  });

  afterEach(() => {
    cleanup();
    open.mockClear();
    vi.unstubAllGlobals();
  });

  it('recusa um trace ID inválido e abre um válido, sem espaços em volta', async () => {
    const user = userEvent.setup();
    render(<TraceExplorer />);
    const input = await screen.findByLabelText('Trace ID');

    await user.type(input, 'não-é-id');
    await user.click(screen.getByRole('button', { name: 'Abrir trace' }));
    expect(open).not.toHaveBeenCalled();
    expect(screen.getByRole('alert').textContent).toContain('32 caracteres');

    await user.clear(input);
    await user.type(input, ' 4bf92f3577b34da6 ');
    await user.click(screen.getByRole('button', { name: 'Abrir trace' }));
    expect(openedQuery(open.mock.calls[0])).toBe('4bf92f3577b34da6');
  });

  it('busca com os filtros do formulário', async () => {
    const user = userEvent.setup();
    render(<TraceExplorer />);
    await user.selectOptions(await screen.findByLabelText('Serviço'), 'transfer-service');
    await user.type(screen.getByLabelText('Duração mínima (ms)'), '250');
    await user.click(screen.getByLabelText('Só traces com erro'));
    await user.click(screen.getByRole('button', { name: 'Buscar no Grafana' }));

    expect(openedQuery(open.mock.calls[0])).toBe(
      '{ resource.service.name = "transfer-service" && status = error && duration > 250ms }',
    );
  });
});
