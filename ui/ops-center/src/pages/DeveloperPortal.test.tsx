import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { getPortal } from '../api';
import { DeveloperPortal } from './DeveloperPortal';

vi.mock('../api', () => ({ getPortal: vi.fn() }));
afterEach(cleanup);

it('liga cada Swagger e bloqueia o que não roda no perfil', async () => {
  const service = (id: string, port: number, available: boolean) => ({
    id,
    name: id,
    description: '',
    swaggerUrl: `http://localhost:${port}/swagger-ui.html`,
    openApiUrl: `http://localhost:${port}/v3/api-docs`,
    available,
    unavailableReason: available ? null : 'requer perfil completo',
  });
  vi.mocked(getPortal).mockResolvedValue({
    profile: 'lite',
    grafanaUrl: 'http://localhost:3000',
    services: [service('account', 8081, true), service('fraud', 8083, false)],
  });
  render(<DeveloperPortal />);

  const account = within(await screen.findByRole('region', { name: 'account' }));
  expect(account.getByRole('link', { name: 'Abrir Swagger' }).getAttribute('href')).toBe(
    'http://localhost:8081/swagger-ui.html',
  );
  const fraud = within(screen.getByRole('region', { name: 'fraud' }));
  expect(fraud.queryByRole('link')).toBeNull();
  expect(fraud.getByText(/requer perfil completo/)).toBeTruthy();
});
