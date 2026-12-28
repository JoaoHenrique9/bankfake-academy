import { usePortal } from '../usePortal';

export function DeveloperPortal() {
  const { portal, error } = usePortal();

  if (error) {
    return (
      <p className="error" role="alert">
        Não foi possível carregar os serviços: {error}
      </p>
    );
  }
  if (!portal) return <p className="muted">Carregando…</p>;

  return (
    <>
      <p className="muted">Documentação interativa (OpenAPI 3) de cada serviço, em outra aba.</p>
      <div className="fault-grid">
        {portal.services.map((s) => (
          <section className="fault-card" key={s.id} aria-label={s.name}>
            <h3>{s.name}</h3>
            <p className="muted">{s.description}</p>
            {s.available ? (
              <p className="links">
                <a href={s.swaggerUrl} target="_blank" rel="noreferrer">
                  Abrir Swagger
                </a>
                <a href={s.openApiUrl} target="_blank" rel="noreferrer">
                  OpenAPI (JSON)
                </a>
              </p>
            ) : (
              <p className="fault-unavailable">🔒 {s.unavailableReason}</p>
            )}
          </section>
        ))}
      </div>
    </>
  );
}
