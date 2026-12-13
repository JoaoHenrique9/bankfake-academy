import type { ReactNode } from 'react';

export type Screen = 'sandbox' | 'chaos';

const SCREENS: { id: Screen; label: string }[] = [
  { id: 'sandbox', label: 'Sandbox' },
  { id: 'chaos', label: 'Chaos Center' },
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
