import { cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createEndpointRule, getCatalog, inject } from '../api';
import type { FaultDescriptor } from '../types';
import { Sandbox } from './Sandbox';

vi.mock('../api', () => ({
  getCatalog: vi.fn(),
  inject: vi.fn(),
  createEndpointRule: vi.fn(),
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

const kafkaFault: FaultDescriptor = {
  id: 'kafka-down',
  name: 'Kafka parado',
  description: 'Derruba o broker Kafka.',
  layer: 'CONTAINER',
  minProfile: 'full',
  available: false,
  unavailableReason: 'requer perfil completo',
  params: [],
};

describe('Sandbox', () => {
  beforeEach(() => {
    vi.mocked(getCatalog).mockResolvedValue([httpFault, kafkaFault]);
    vi.mocked(inject).mockResolvedValue({} as never);
    vi.mocked(createEndpointRule).mockResolvedValue({} as never);
  });

  afterEach(() => {
    cleanup();
    vi.clearAllMocks();
  });

  it('mostra o motivo de indisponibilidade e injeta com os parâmetros editados', async () => {
    const user = userEvent.setup();
    render(<Sandbox />);

    const httpCard = await screen.findByRole('region', { name: 'HTTP 500' });
    const kafkaCard = screen.getByRole('region', { name: 'Kafka parado' });

    expect(within(kafkaCard).getByText('requer perfil completo')).toBeTruthy();
    expect(
      (within(kafkaCard).getByRole('button', { name: 'Injetar' }) as HTMLButtonElement).disabled,
    ).toBe(true);

    const percent = within(httpCard).getByLabelText('Percentual');
    await user.clear(percent);
    await user.type(percent, '50');
    await user.click(within(httpCard).getByRole('button', { name: 'Injetar' }));

    expect(inject).toHaveBeenCalledWith('http-500', { percent: '50' });
  });

  it('envia a regra por endpoint com método nulo quando o campo está vazio', async () => {
    const user = userEvent.setup();
    render(<Sandbox />);
    await screen.findByRole('region', { name: 'HTTP 500' });

    await user.type(screen.getByLabelText('Rota (padrão Ant)'), '/accounts/**');
    await user.click(screen.getByRole('button', { name: 'Criar regra' }));

    expect(createEndpointRule).toHaveBeenCalledWith(
      'account-service',
      expect.objectContaining({
        direction: 'INBOUND',
        method: null,
        target: '/accounts/**',
        type: 'STATUS',
        percent: 100,
        status: 500,
      }),
      undefined,
    );
  });
});
