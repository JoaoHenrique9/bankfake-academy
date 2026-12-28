import { describe, expect, it } from 'vitest';
import { exploreUrl, isTraceId, traceQuery } from './grafana';

const any = { service: '', onlyErrors: false, minDurationMs: null, httpStatus: null };

describe('traceQuery', () => {
  it('sem filtro busca tudo', () => {
    expect(traceQuery(any)).toBe('{}');
  });

  it('combina os filtros', () => {
    expect(
      traceQuery({ service: 'transfer-service', onlyErrors: true, minDurationMs: 500, httpStatus: 503 }),
    ).toBe(
      '{ resource.service.name = "transfer-service" && status = error && span.http.response.status_code = 503 && duration > 500ms }',
    );
  });
});

describe('isTraceId', () => {
  it('aceita hexadecimal de até 32 caracteres', () => {
    expect(isTraceId('4bf92f3577b34da6a3ce929d0e0e4736')).toBe(true);
    expect(isTraceId('4BF92')).toBe(true);
    for (const bad of ['', 'xyz', `${'a'.repeat(33)}`, 'abc def', '{ status = error }']) {
      expect(isTraceId(bad)).toBe(false);
    }
  });
});

describe('exploreUrl', () => {
  it('abre o painel do Tempo com a consulta e o período', () => {
    const url = new URL(exploreUrl('http://localhost:3000/', '{ status = error }', 'now-1h'));
    expect(url.origin + url.pathname).toBe('http://localhost:3000/explore');
    const { trace } = JSON.parse(url.searchParams.get('panes') as string);
    expect(trace.datasource).toBe('tempo');
    expect(trace.queries[0]).toMatchObject({ queryType: 'traceql', query: '{ status = error }' });
    expect(trace.range).toEqual({ from: 'now-1h', to: 'now' });
  });
});
