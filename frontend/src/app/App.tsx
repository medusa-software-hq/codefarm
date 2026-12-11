import '../styles/base.css';
import './App.css';
import { useCallback, useEffect, useState } from 'react';
import {
  type ListedRepository,
  createCycle,
  getRepositories,
  isCurrent,
  isEditable,
} from '../api.ts';
import { CycleView } from '../cycle/CycleView.tsx';
import { Inbox } from '../inbox/Inbox.tsx';
import { statusOf } from '../model/status.ts';
import { ApiKeysPage } from '../settings/ApiKeys.tsx';
import { RepositoriesPage } from '../settings/Repositories.tsx';
import { Sidebar } from '../sidebar/Sidebar.tsx';
import { TaskDialog } from '../task/TaskDialog.tsx';
import { TaskPanel } from '../task/TaskPanel.tsx';
import { messageOf, useCycles } from './data.ts';
import { type Route, navigate, useRoute, views, withTask } from './route.ts';

/** How long an error shows, in milliseconds. */
const toastMs = 4000;

/**
 * Codefarm: a sidebar of cycles, an inbox of what needs the person, each cycle as a board, list or
 * graph, and a task's detail in a panel beside them. Where the person is lives in the address, so
 * every view can be linked to and Back works.
 */
export function App() {
  const route = useRoute();
  const [toast, setToast] = useState<string | null>(null);
  const [composing, setComposing] = useState(false);
  const [repositories, setRepositories] = useState<readonly ListedRepository[] | null>(null);

  const fail = useCallback((error: unknown) => setToast(messageOf(error)), []);
  useEffect(() => {
    if (toast === null) {
      return;
    }
    const timer = setTimeout(() => setToast(null), toastMs);
    return () => clearTimeout(timer);
  }, [toast]);

  const viewedId = route.page === 'cycle' ? route.id : null;
  const { cycles, current, cycle, refresh } = useCycles(viewedId, fail);

  const readRepositories = useCallback(async () => {
    try {
      setRepositories(await getRepositories());
    } catch (error) {
      fail(error);
    }
  }, [fail]);
  // Read again on every page, so tasks written next see the list as it is
  useEffect(() => void readRepositories(), [readRepositories, route.page]);

  /** Does [action], then reads what it changed again; tells the person if it failed. */
  const act = useCallback(
    async (action: () => Promise<unknown>) => {
      try {
        await action();
      } catch (error) {
        fail(error);
      }
      await refresh();
    },
    [fail, refresh],
  );

  const viewed = viewedId === null ? null : cycle(viewedId);
  const viewedSummary = cycles?.find(({ id }) => id === viewedId);
  const currentSummary = cycles?.find(({ state }) => isCurrent(state));
  const openTask = route.page === 'inbox' || route.page === 'cycle' ? route.task : null;
  const panelCycle = route.page === 'cycle' ? viewed : current;
  const canCompose = viewed !== null && isEditable(viewed.state);
  const attention =
    current?.tasks.filter(
      ({ stage, state }) => statusOf(stage, state, current.state).ask !== undefined,
    ).length ?? 0;

  const open = (task: string | null) => navigate(withTask(route, task));

  useKeys({
    route,
    canCompose,
    currentId: currentSummary?.id ?? null,
    onCompose: () => setComposing(true),
  });

  return (
    <div className="app">
      <Sidebar
        cycles={cycles}
        route={route}
        attention={attention}
        onNewDraft={() =>
          void act(async () => {
            const id = await createCycle();
            navigate({ page: 'cycle', id, view: 'board', task: null });
          })
        }
      />

      <main className="app-main">
        {route.page === 'inbox' && <Inbox current={current} onOpen={open} act={act} />}
        {route.page === 'cycle' &&
          (viewedSummary !== undefined ? (
            <CycleView
              cycle={viewed}
              summary={viewedSummary}
              view={route.view}
              selected={route.task}
              onView={(view) => navigate({ ...route, view }, { replace: true })}
              onSelect={open}
              onNewTask={() => setComposing(true)}
              act={act}
            />
          ) : (
            cycles !== null && <div className="empty">There’s no such cycle.</div>
          ))}
        {route.page === 'repositories' && (
          <RepositoriesPage repositories={repositories} onChanged={readRepositories} act={act} />
        )}
        {route.page === 'api-keys' && <ApiKeysPage onError={fail} act={act} />}
      </main>

      {openTask !== null && (
        <TaskPanel
          key={openTask}
          id={openTask}
          cycle={panelCycle}
          repositories={repositories ?? []}
          onOpen={open}
          onClose={() => open(null)}
          onError={fail}
          act={act}
        />
      )}

      {composing && viewed !== null && canCompose && (
        <TaskDialog
          cycle={viewed}
          repositories={repositories ?? []}
          onClose={() => setComposing(false)}
          onSaved={(id) => {
            setComposing(false);
            open(id);
          }}
          act={act}
        />
      )}

      {toast !== null && (
        <div className="toast" role="alert" onClick={() => setToast(null)}>
          {toast}
        </div>
      )}
    </div>
  );
}

/**
 * The keys that move around: c writes a task, i opens the inbox, . the current cycle, 1 to 3 switch
 * the cycle's view, and Escape closes the task open.
 */
function useKeys({
  route,
  canCompose,
  currentId,
  onCompose,
}: {
  readonly route: Route;
  readonly canCompose: boolean;
  readonly currentId: string | null;
  readonly onCompose: () => void;
}) {
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement;
      if (
        event.metaKey ||
        event.ctrlKey ||
        event.altKey ||
        target.closest('input, textarea, select, [contenteditable], [role="dialog"]') !== null
      ) {
        return;
      }
      if (event.key === 'Escape') {
        navigate(withTask(route, null));
      } else if (event.key === 'c' && canCompose) {
        event.preventDefault();
        onCompose();
      } else if (event.key === 'i') {
        navigate({ page: 'inbox', task: null });
      } else if (event.key === '.' && currentId !== null) {
        navigate({ page: 'cycle', id: currentId, view: 'board', task: null });
      } else if (route.page === 'cycle' && ['1', '2', '3'].includes(event.key)) {
        navigate({ ...route, view: views[Number(event.key) - 1]! }, { replace: true });
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [route, canCompose, currentId, onCompose]);
}
