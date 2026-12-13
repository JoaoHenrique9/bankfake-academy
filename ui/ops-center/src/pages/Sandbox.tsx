import { useEffect, useState } from 'react';
import {
  createEndpointRule,
  getCatalog,
  inject,
} from '../api';
import { EndpointRuleForm } from '../components/EndpointRuleForm';
import { FaultCard } from '../components/FaultCard';
import type { EndpointRule, FaultDescriptor, Layer } from '../types';

const LAYER_ORDER: Layer[] = ['CONTAINER', 'NETWORK', 'JVM', 'ENDPOINT'];
const LAYER_TITLES: Record<Layer, string> = {
  CONTAINER: 'Contêiner',
  NETWORK: 'Rede',
  JVM: 'JVM',
  ENDPOINT: 'Endpoint',
};

interface Feedback {
  kind: 'ok' | 'error';
  text: string;
}

function errorText(error: unknown): string {
  return error instanceof Error ? error.message : 'Erro inesperado.';
}

export function Sandbox() {
  const [catalog, setCatalog] = useState<FaultDescriptor[] | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [feedback, setFeedback] = useState<Feedback | null>(null);

  useEffect(() => {
    let cancelled = false;
    getCatalog()
      .then((items) => {
        if (!cancelled) setCatalog(items);
      })
      .catch((error: unknown) => {
        if (!cancelled) setLoadError(errorText(error));
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const nameOf = (faultId: string) =>
    catalog?.find((item) => item.id === faultId)?.name ?? faultId;

  const handleInject = async (faultId: string, params: Record<string, string>) => {
    setFeedback(null);
    try {
      await inject(faultId, params);
      setFeedback({ kind: 'ok', text: `Falha injetada: ${nameOf(faultId)}.` });
    } catch (error) {
      setFeedback({ kind: 'error', text: errorText(error) });
    }
  };

  const handleEndpointRule = async (
    service: string,
    rule: EndpointRule,
    durationSeconds?: number,
  ) => {
    setFeedback(null);
    try {
      await createEndpointRule(service, rule, durationSeconds);
      setFeedback({ kind: 'ok', text: `Regra criada no ${service}.` });
    } catch (error) {
      setFeedback({ kind: 'error', text: errorText(error) });
    }
  };

  return (
    <>
      {feedback && (
        <p className={feedback.kind === 'error' ? 'error' : 'ok'} role="status">
          {feedback.text}
        </p>
      )}
      {loadError && (
        <p className="error" role="alert">
          Não foi possível carregar o catálogo: {loadError}
        </p>
      )}
      {catalog === null && !loadError && <p className="muted">Carregando catálogo…</p>}
      {catalog &&
        LAYER_ORDER.map((layer) => {
          const items = catalog.filter((item) => item.layer === layer);
          if (items.length === 0) return null;
          return (
            <section className="layer-group" key={layer}>
              <h2>{LAYER_TITLES[layer]}</h2>
              <div className="fault-grid">
                {items.map((item) => (
                  <FaultCard key={item.id} fault={item} onInject={handleInject} />
                ))}
              </div>
            </section>
          );
        })}
      <section className="layer-group">
        <h2>Falha por endpoint</h2>
        <EndpointRuleForm onSubmit={handleEndpointRule} />
      </section>
    </>
  );
}
