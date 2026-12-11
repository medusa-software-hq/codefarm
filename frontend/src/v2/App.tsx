import '../App.css';
import './v2.css';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  type Cycle,
  type CycleSummary,
  type ListedRepository,
  createCycle,
  getCycle,
  getRepositories,
  isCurrent,
  listCycles,
} from '../api.ts';
import { CycleView, type ViewMode } from './CycleView.tsx';
import { Inbox } from './Inbox.tsx';
import { statusOf } from './model.ts';
import { NewTask } from './NewTask.tsx';
import { ApiKeysPage, RepositoriesPage } from './Settings.tsx';
import { Sidebar } from './Sidebar.tsx';
import { TaskPanel } from './TaskPanel.tsx';

export type Route =
  | { readonly page: 'inbox' }
  | { readonly page: 'cycle'; readonly id: string }
  | { readonly page: 'repositories' }
  | { readonly page: 'api-keys' };

/** Reads the cycles and one cycle again every so often, to follow what runs. */
function usePolling(fn: () => void, ms: number, deps: readonly unknown[]) {
  useEffect(() => {
    fn();
    const timer = setInterval(fn, ms);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);
}

export const messageOf = (error: unknown) =>
  error instanceof Error ? error.message : String(error);

/**
 * Codefarm, re-imagined: a sidebar of cycles that scales (the current one, those planned, and the
 * history), an inbox of what needs the person across them, each cycle as a board, list or graph,
 * and a task's detail in a panel beside it, led by what to do next.
 */
export function App() {
  const [cycles, setCycles] = useState<readonly CycleSummary[]>([]);
  const [route, setRoute] = useState<Route>({ page: 'inbox' });
  const [cycle, setCycle] = useState<Cycle | null>(null);
  const [current, setCurrent] = useState<Cycle | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [mode, setMode] = useState<ViewMode>('board');
  const [composing, setComposing] = useState(false);
  const [repositories, setRepositories] = useState<readonly ListedRepository[]>([]);
  const [toast, setToast] = useState<string | null>(null);

  const fail = useCallback((error: unknown) => setToast(messageOf(error)), []);
  useEffect(() => {
    if (toast === null) {
      return;
    }
    const timer = setTimeout(() => setToast(null), 4000);
    return () => clearTimeout(timer);
  }, [toast]);

  const currentSummary = cycles.find((summary) => isCurrent(summary.state));
  const viewedId = route.page === 'cycle' ? route.id : null;

  const refresh = useCallback(async () => {
    try {
      const fresh = await listCycles();
      setCycles(fresh);
      const now = fresh.find((summary) => isCurrent(summary.state));
      if (now !== undefined) {
        setCurrent(await getCycle(now.id));
      }
      if (viewedId !== null) {
        setCycle(await getCycle(viewedId));
      }
    } catch (error) {
      fail(error);
    }
  }, [viewedId, fail]);

  usePolling(() => void refresh(), 1500, [refresh]);
  useEffect(() => {
    void getRepositories().then(setRepositories, fail);
  }, [fail, route]);

  const navigate = useCallback((next: Route) => {
    setRoute(next);
    setSelected(null);
    if (next.page !== 'cycle') {
      setCycle(null);
    }
  }, []);

  const attention = useMemo(
    () =>
      current?.tasks.filter(
        (task) => statusOf(task.stage, task.state, current.state).lane === 'attention',
      ).length ?? 0,
    [current],
  );

  const viewed = cycle !== null && cycle.id === viewedId ? cycle : null;
  const canCompose = viewed !== null && (viewed.state === 'editing' || viewed.state === 'draft');

  // Keys: c writes a task, g i opens the inbox, 1-3 switch views, Esc closes
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement;
      if (target.closest('input, textarea, select, [contenteditable]')) {
        return;
      }
      if (event.metaKey || event.ctrlKey || event.altKey) {
        return;
      }
      if (event.key === 'Escape') {
        setSelected(null);
        setComposing(false);
      } else if (event.key === 'c' && canCompose) {
        event.preventDefault();
        setComposing(true);
      } else if (event.key === 'i') {
        navigate({ page: 'inbox' });
      } else if (event.key === '.' && currentSummary !== undefined) {
        navigate({ page: 'cycle', id: currentSummary.id });
      } else if (route.page === 'cycle' && ['1', '2', '3'].includes(event.key)) {
        setMode((['graph', 'board', 'list'] as const)[Number(event.key) - 1]!);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [canCompose, currentSummary, navigate, route.page]);

  const openTask = (cycleId: string, taskId: string) => {
    if (viewedId !== cycleId) {
      setRoute({ page: 'cycle', id: cycleId });
    }
    setSelected(taskId);
  };

  return (
    <div className="v2">
      <Sidebar
        cycles={cycles}
        route={route}
        attention={attention}
        onNavigate={navigate}
        onNewDraft={async () => {
          try {
            const id = await createCycle();
            await refresh();
            navigate({ page: 'cycle', id });
          } catch (error) {
            fail(error);
          }
        }}
      />

      <main className="v2-main">
        {route.page === 'inbox' && (
          <Inbox
            current={current}
            onOpen={(taskId) => current !== null && openTask(current.id, taskId)}
            onChanged={refresh}
            onError={fail}
          />
        )}
        {route.page === 'cycle' &&
          (viewed === null ? (
            <div className="v2-empty">Loading…</div>
          ) : (
            <CycleView
              cycle={viewed}
              summary={cycles.find(({ id }) => id === viewed.id)}
              mode={mode}
              selected={selected}
              onMode={setMode}
              onSelect={setSelected}
              onCompose={() => setComposing(true)}
              onChanged={refresh}
              onNavigate={navigate}
              onError={fail}
            />
          ))}
        {route.page === 'repositories' && <RepositoriesPage onError={fail} />}
        {route.page === 'api-keys' && <ApiKeysPage onError={fail} />}
      </main>

      {selected !== null && (route.page === 'cycle' || route.page === 'inbox') && (
        <TaskPanel
          key={selected}
          id={selected}
          cycle={viewed ?? current}
          repositories={repositories}
          onOpen={setSelected}
          onClose={() => setSelected(null)}
          onChanged={refresh}
          onError={fail}
        />
      )}

      {composing && viewed !== null && (
        <NewTask
          cycle={viewed}
          repositories={repositories}
          onClose={() => setComposing(false)}
          onCreated={async (id) => {
            setComposing(false);
            await refresh();
            setSelected(id);
          }}
          onError={fail}
        />
      )}

      {toast !== null && (
        <div className="v2-toast" role="alert" onClick={() => setToast(null)}>
          {toast}
        </div>
      )}
    </div>
  );
}
