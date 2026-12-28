// Monta links do Grafana Explore com o Tempo. A tela não desenha traces: quem mostra é o Grafana.

const TEMPO_UID = 'tempo'; // infra/grafana/provisioning/datasources/datasources.yaml

export interface TraceFilter {
  service: string; // vazio = todos
  onlyErrors: boolean;
  minDurationMs: number | null;
  httpStatus: number | null;
}

// O Tempo aceita traceId sem os zeros à esquerda.
export function isTraceId(text: string): boolean {
  return /^[0-9a-f]{1,32}$/i.test(text);
}

export function traceQuery(filter: TraceFilter): string {
  const conditions: string[] = [];
  if (filter.service) conditions.push(`resource.service.name = "${filter.service}"`);
  if (filter.onlyErrors) conditions.push('status = error');
  if (filter.httpStatus !== null) {
    conditions.push(`span.http.response.status_code = ${filter.httpStatus}`);
  }
  if (filter.minDurationMs !== null) conditions.push(`duration > ${filter.minDurationMs}ms`);
  return conditions.length === 0 ? '{}' : `{ ${conditions.join(' && ')} }`;
}

// `query` é TraceQL ou um traceId; `from` usa a sintaxe do Grafana (now-1h).
export function exploreUrl(grafanaUrl: string, query: string, from: string): string {
  const panes = {
    trace: {
      datasource: TEMPO_UID,
      queries: [
        {
          refId: 'A',
          datasource: { type: 'tempo', uid: TEMPO_UID },
          queryType: 'traceql',
          query,
          limit: 20,
          tableType: 'traces',
        },
      ],
      range: { from, to: 'now' },
    },
  };
  const params = new URLSearchParams({
    schemaVersion: '1',
    panes: JSON.stringify(panes),
    orgId: '1',
  });
  return `${grafanaUrl.replace(/\/$/, '')}/explore?${params}`;
}
