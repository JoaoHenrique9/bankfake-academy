import { useEffect, useState } from 'react';
import { Layout, type Screen } from './components/Layout';
import { ChaosCenter } from './pages/ChaosCenter';
import { Sandbox } from './pages/Sandbox';

const TITLES: Record<Screen, string> = {
  sandbox: 'Sandbox',
  chaos: 'Chaos Center',
};

// Roteamento por hash (#/sandbox, #/chaos), sem biblioteca de rotas.
function screenFromHash(hash: string): Screen {
  return hash === '#/chaos' ? 'chaos' : 'sandbox';
}

export function App() {
  const [screen, setScreen] = useState<Screen>(() => screenFromHash(window.location.hash));

  useEffect(() => {
    const onHashChange = () => setScreen(screenFromHash(window.location.hash));
    window.addEventListener('hashchange', onHashChange);
    return () => window.removeEventListener('hashchange', onHashChange);
  }, []);

  return (
    <Layout screen={screen}>
      <h1>{TITLES[screen]}</h1>
      {screen === 'chaos' ? <ChaosCenter /> : <Sandbox />}
    </Layout>
  );
}
