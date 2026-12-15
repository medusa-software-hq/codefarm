import './App.css';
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
  observeCycle,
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

/**
 * Calls [refresh] whenever a watched cycle may have changed (the one viewed, and the current one),
 * when the tab regains focus, and when it changes, with at most one call in flight: a signal
 * that comes during one calls it once more after.
 */
function useRefreshOnChange(refresh: () => Promise<void>, watched: readonly string[]) {
  const key = [...new Set(watched)].sort().join(',');
  useEffect(() => {
    let running = false;
    let again = false;
    const run = () => {
      if (running) {
        again = true;
        return;
      }
      running = true;
      void refresh().finally(() => {
        running = false;
        if (again) {
          again = false;
          run();
        }
      });
    };
    run();
    const controller = new AbortController();
    for (const id of key === '' ? [] : key.split(',')) {
      void observeCycle(id, run, controller.signal);
    }
    window.addEventListener('focus', run);
    return () => {
      controller.abort();
      window.removeEventListener('focus', run);
    };
  }, [refresh, key]);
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
  const [cyclesRead, setCyclesRead] = useState(false);
  const [route, setRoute] = useState<Route>({ page: 'inbox' });
  // Every cycle read so far, so going back to one shows it at once while it's read again
  const [read, setRead] = useState<ReadonlyMap<string, Cycle>>(new Map());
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

  const remember = useCallback((cycle: Cycle) => {
    setRead((previous) => new Map(previous).set(cycle.id, cycle));
    return cycle;
  }, []);

  const refresh = useCallback(async () => {
    try {
      // The viewed cycle first, alongside the list, so a cycle just opened fills in soonest
      const [fresh, viewedCycle] = await Promise.all([
        listCycles(),
        viewedId !== null ? getCycle(viewedId) : Promise.resolve(null),
      ]);
      setCycles(fresh);
      setCyclesRead(true);
      if (viewedCycle !== null) {
        remember(viewedCycle);
      }
      const now = fresh.find((summary) => isCurrent(summary.state));
      if (now !== undefined) {
        setCurrent(remember(now.id === viewedCycle?.id ? viewedCycle : await getCycle(now.id)));
      }
    } catch (error) {
      fail(error);
    }
  }, [viewedId, fail, remember]);

  useRefreshOnChange(
    refresh,
    [viewedId, currentSummary?.id].filter((id): id is string => id !== null && id !== undefined),
  );
  useEffect(() => {
    void getRepositories().then(setRepositories, fail);
  }, [fail, route]);

  const navigate = useCallback((next: Route) => {
    setRoute(next);
    setSelected(null);
  }, []);

  const attention = useMemo(
    () =>
      current?.tasks.filter(
        (task) => statusOf(task.stage, task.state, current.state).lane === 'attention',
      ).length ?? 0,
    [current],
  );

  const viewed = viewedId !== null ? (read.get(viewedId) ?? null) : null;
  const viewedSummary = cycles.find(({ id }) => id === viewedId);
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
        loading={!cyclesRead}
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
          (viewed === null && viewedSummary === undefined ? null : (
            <CycleView
              cycle={
                viewed ?? {
                  id: viewedSummary!.id,
                  number: viewedSummary!.number,
                  state: viewedSummary!.state,
                  tasks: [],
                }
              }
              loading={viewed === null}
              summary={viewedSummary}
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
