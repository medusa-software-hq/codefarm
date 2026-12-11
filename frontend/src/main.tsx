import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App.tsx';
import { App as Reimagined } from './v2/App.tsx';

const root = document.getElementById('root');
if (root === null) {
  throw new Error('The page has no #root element');
}

// A build for prototyping UI answers the API from a fake of the service, in the browser
if (import.meta.env.MODE === 'mock') {
  const { startMock } = await import('./mock/start.ts');
  startMock();
}

createRoot(root).render(
  <StrictMode>
    {import.meta.env.MODE === 'mock' && !location.pathname.startsWith('/classic') ? (
      <Reimagined />
    ) : (
      <App />
    )}
  </StrictMode>,
);
