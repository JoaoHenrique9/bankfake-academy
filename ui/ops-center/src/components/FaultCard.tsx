import { useId, useState } from 'react';
import type { FaultDescriptor } from '../types';

export function defaultParams(fault: FaultDescriptor): Record<string, string> {
  return Object.fromEntries(fault.params.map((p) => [p.name, p.default]));
}

export function FaultCard({
  fault,
  onInject,
}: {
  fault: FaultDescriptor;
  onInject: (faultId: string, params: Record<string, string>) => Promise<void>;
}) {
  const [values, setValues] = useState<Record<string, string>>(() => defaultParams(fault));
  const [pending, setPending] = useState(false);
  const baseId = useId();
  const headingId = `${baseId}-title`;

  const submit = async () => {
    setPending(true);
    try {
      await onInject(fault.id, values);
    } finally {
      setPending(false);
    }
  };

  return (
    <section className="fault-card" aria-labelledby={headingId}>
      <h3 id={headingId}>{fault.name}</h3>
      <p className="muted">{fault.description}</p>
      {!fault.available && fault.unavailableReason && (
        <p className="fault-unavailable">{fault.unavailableReason}</p>
      )}
      {fault.params.map((p) => {
        const inputId = `${baseId}-${p.name}`;
        return (
          <div className="field" key={p.name}>
            <label htmlFor={inputId}>{p.label}</label>
            <input
              id={inputId}
              value={values[p.name] ?? ''}
              onChange={(event) =>
                setValues((prev) => ({ ...prev, [p.name]: event.target.value }))
              }
            />
          </div>
        );
      })}
      <button type="button" disabled={!fault.available || pending} onClick={submit}>
        Injetar
      </button>
    </section>
  );
}
