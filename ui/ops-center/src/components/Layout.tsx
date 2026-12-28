import type { ReactNode } from 'react';

export type Screen = 'mission' | 'load' | 'traces' | 'sandbox' | 'chaos' | 'portal';

export const SCREENS: { id: Screen; label: string }[] = [
  { id: 'mission', label: 'Mission Control' },
  { id: 'load', label: 'Load Generator' },
  { id: 'traces', label: 'Trace Explorer' },
  { id: 'sandbox', label: 'Sandbox' },
  { id: 'chaos', label: 'Chaos Center' },
  { id: 'portal', label: 'Developer Portal' },
];

export function Layout({
  screen,
  children,
}: {
  screen: Screen;
  children: ReactNode;
}) {
  return (
    <div className="layout">
      <header className="topbar">
        <strong className="brand">BankFake Ops</strong>
        <nav>
          {SCREENS.map((s) => (
            <a
              key={s.id}
              href={`#/${s.id}`}
              className={s.id === screen ? 'nav-link active' : 'nav-link'}
              aria-current={s.id === screen ? 'page' : undefined}
            >
              {s.label}
            </a>
          ))}
        </nav>
      </header>
      <main className="content">{children}</main>
    </div>
  );
}
