import { afterEach, describe, expect, it, vi } from 'vitest';
import { inject } from './api';

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('api.inject', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('envia POST /api/faults com o corpo esperado', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      jsonResponse(201, { id: 'a1', faultId: 'http-500' }),
    );
    vi.stubGlobal('fetch', fetchMock);

    const result = await inject('http-500', { percent: '30' }, 120);

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe('/api/faults');
    expect(init.method).toBe('POST');
    expect(init.headers).toEqual({ 'Content-Type': 'application/json' });
    expect(JSON.parse(init.body)).toEqual({
      faultId: 'http-500',
      params: { percent: '30' },
      durationSeconds: 120,
    });
    expect(result).toEqual({ id: 'a1', faultId: 'http-500' });
  });

  it('transforma um 409 na mensagem do servidor em Error', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        jsonResponse(409, {
          title: 'Conflict',
          status: 409,
          detail: 'Problema generico',
          message: 'conflita com circuit-breaker-open ativa',
        }),
      ),
    );

    await expect(inject('retry-storm', {})).rejects.toThrow(
      'conflita com circuit-breaker-open ativa',
    );
  });
});
