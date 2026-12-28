import { useEffect, useState } from 'react';
import { getPortal } from './api';
import { errorText } from './format';
import type { Portal } from './types';

export function usePortal(): { portal: Portal | null; error: string | null } {
  const [portal, setPortal] = useState<Portal | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    getPortal()
      .then((p) => {
        if (!cancelled) setPortal(p);
      })
      .catch((err: unknown) => {
        if (!cancelled) setError(errorText(err));
      });
    return () => {
      cancelled = true;
    };
  }, []);

  return { portal, error };
}
