import { getResponse } from 'msw';
import { handlers } from './handlers.ts';
import { reset } from './store.ts';

/**
 * Answers the frontend's API calls in the browser, from a fake of the service, for building the UI
 * without a backend. A badge in the corner says so, and starts the sample data over.
 */
export function startMock() {
  // Answered in the page rather than by a Service Worker, which some browsers and embedded
  // panes don't register
  const realFetch = globalThis.fetch.bind(globalThis);
  globalThis.fetch = async (input, init) => {
    const request = new Request(input, init);
    if (new URL(request.url).pathname.startsWith('/api/')) {
      return (
        (await getResponse(handlers, request)) ??
        Response.json({ error: 'The fake backend has no such route' }, { status: 404 })
      );
    }
    return realFetch(input, init);
  };

  const badge = document.createElement('button');
  badge.textContent = 'Fake backend · reset data';
  badge.title =
    'Every answer here is made up in your browser. Click to start over from the samples.';
  Object.assign(badge.style, {
    position: 'fixed',
    left: '50%',
    transform: 'translateX(-50%)',
    bottom: '12px',
    zIndex: '1000',
    padding: '4px 10px',
    font: '12px system-ui, sans-serif',
    color: '#7a4b00',
    background: '#fff4d6',
    border: '1px solid #e8c36a',
    borderRadius: '999px',
    cursor: 'pointer',
    opacity: '0.85',
  });
  badge.addEventListener('click', () => {
    reset();
    location.reload();
  });
  document.body.append(badge);
}
