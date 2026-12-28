import { type ComponentType, useEffect, useState } from 'react';
import { Layout, SCREENS, type Screen } from './components/Layout';
import { ChaosCenter } from './pages/ChaosCenter';
import { DeveloperPortal } from './pages/DeveloperPortal';
import { LoadGenerator } from './pages/LoadGenerator';
import { MissionControl } from './pages/MissionControl';
import { Sandbox } from './pages/Sandbox';
import { TraceExplorer } from './pages/TraceExplorer';

const PAGES: Record<Screen, ComponentType> = {
  mission: MissionControl,
  load: LoadGenerator,
  traces: TraceExplorer,
  sandbox: Sandbox,
  chaos: ChaosCenter,
  portal: DeveloperPortal,
};

// Roteamento por hash (#/mission, #/chaos...), sem biblioteca de rotas.
function screenFromHash(hash: string): Screen {
  return SCREENS.find((s) => hash === `#/${s.id}`)?.id ?? 'mission';
}

export function App() {
  const [screen, setScreen] = useState<Screen>(() => screenFromHash(window.location.hash));

  useEffect(() => {
    const onHashChange = () => setScreen(screenFromHash(window.location.hash));
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  const Page = PAGES[screen];
  return (
    <Layout screen={screen}>
      <h1>{SCREENS.find((s) => s.id === screen)?.label}</h1>
      <Page />
    </Layout>
  );
}
