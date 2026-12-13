import { http, HttpResponse } from 'msw/http';
import type { TaskForm } from '../api.ts';
import * as store from './store.ts';

/**
 * How long the fake service takes to answer, so loading states show: 120ms, or what `?latency=`
 * in the address asks for, to look at them slowly.
 */
const latencyMs = Number(new URLSearchParams(window.location.search).get('latency') ?? 120) || 0;

const delay = () => new Promise((resolve) => setTimeout(resolve, latencyMs));

/** Answers as the service does: JSON with 200, nothing with 204, or `{ error }`. */
async function answer<T>(result: store.Result<T>, empty = 204) {
  await delay();
  if (!result.ok) {
    return HttpResponse.json({ error: result.error }, { status: result.status });
  }
  return result.value === undefined
    ? new HttpResponse(null, { status: empty })
    : HttpResponse.json(result.value);
}

const param = (value: string | readonly string[] | undefined) => String(value);

/** The service's API, at `/api/*` as the frontend calls it. */
export const handlers = [
  http.get('/api/cycles', () => answer(store.listCycles())),
  http.post('/api/cycles', () => answer(store.createCycle())),
  http.post('/api/cycles/next', () => answer(store.nextCycle())),
  http.get('/api/cycles/:id', ({ params }) => answer(store.getCycle(param(params['id'])))),
  http.delete('/api/cycles/:id', ({ params }) => answer(store.deleteCycle(param(params['id'])))),
  http.post('/api/cycles/:id/run', ({ params }) => answer(store.runCycle(param(params['id'])))),
  http.post('/api/cycles/:id/stop', ({ params }) => answer(store.stopCycle(param(params['id'])))),
  http.post('/api/cycles/:id/tasks', async ({ params, request }) =>
    answer(store.addTask(param(params['id']), (await request.json()) as TaskForm)),
  ),

  http.get('/api/tasks/:id', ({ params }) => answer(store.getTask(param(params['id'])))),
  http.put('/api/tasks/:id', async ({ params, request }) =>
    answer(store.editTask(param(params['id']), (await request.json()) as TaskForm)),
  ),
  http.delete('/api/tasks/:id', ({ params }) => answer(store.deleteTask(param(params['id'])))),
  http.put('/api/tasks/:id/dependencies', async ({ params, request }) => {
    const body = (await request.json()) as { dependsOn: string[] };
    return answer(store.setDependencies(param(params['id']), body.dependsOn));
  }),
  http.post('/api/tasks/:id/feedback', async ({ params, request }) => {
    const body = (await request.json()) as { content: string; kind?: 'changes' | 'question' };
    return answer(store.sendFeedback(param(params['id']), body.content, body.kind), 202);
  }),
  http.post('/api/tasks/:id/retry', ({ params }) => answer(store.retry(param(params['id'])), 202)),
  http.post('/api/tasks/:id/approve', async ({ params, request }) =>
    answer(
      store.approve(
        param(params['id']),
        ((await request.json().catch(() => ({}))) as { comment?: string }).comment,
      ),
      202,
    ),
  ),
  http.post('/api/tasks/:id/cancel', ({ params }) => answer(store.cancel(param(params['id'])))),

  http.get('/api/repositories', () => answer(store.getRepositories())),
  http.post('/api/repositories', async ({ request }) => {
    const body = (await request.json()) as { name: string };
    return answer(store.addRepository(body.name));
  }),
  http.delete('/api/repositories/:owner/:name', ({ params }) =>
    answer(store.removeRepository(`${param(params['owner'])}/${param(params['name'])}`)),
  ),

  http.get('/api/api-keys', () => answer(store.getApiKeys())),
  http.post('/api/api-keys', async ({ request }) => {
    const body = (await request.json()) as { name: string };
    return answer(store.createApiKey(body.name));
  }),
  http.delete('/api/api-keys/:id', ({ params }) => answer(store.revokeApiKey(param(params['id'])))),
];
