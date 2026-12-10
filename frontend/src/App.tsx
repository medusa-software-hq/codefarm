import './App.css';
import { useCallback, useEffect, useState } from 'react';
import {
  type Cycle,
  type ListedRepository,
  type Task,
  type TaskForm,
  addRepository,
  addTask,
  approve,
  cancel,
  deleteTask,
  editTask,
  getCycle,
  getRepositories,
  getTask,
  nextCycle,
  removeRepository,
  retry,
  runCycle,
  sendFeedback,
  setDependencies,
  stopCycle,
} from './api.ts';
import { type Dependency, Graph } from './Graph.tsx';
import { Repositories } from './Repositories.tsx';
import { TaskEditor } from './TaskEditor.tsx';
import { TaskRun } from './TaskRun.tsx';

/** How often a running cycle is read again, to follow it. */
const cycleInterval = 2000;

/** How often the task open is read again while its cycle runs, to follow its log. */
const taskInterval = 1000;

const messageOf = (error: unknown) => (error instanceof Error ? error.message : String(error));

/**
 * What's open in the side panel: a task of the cycle, a new task being written, the repositories
 * tasks may work on, or nothing.
 */
type Selection =
  | { readonly kind: 'task'; readonly id: string }
  | { readonly kind: 'new' }
  | { readonly kind: 'repositories' }
  | null;

const cycleLabels = { editing: 'Editing', running: 'Running', done: 'Done' } as const;

/**
 * The person's cycle, as a graph of its tasks. While it's edited, they add tasks, connect them, and
 * edit each in the side panel; then they run it, which the service's worker does, each job in a
 * sandbox of its own, and the side panel follows the task selected as it runs.
 */
export function App() {
  const [cycle, setCycle] = useState<Cycle | null>(null);
  const [selection, setSelection] = useState<Selection>(null);
  const [task, setTask] = useState<Task | null>(null);
  const [repositories, setRepositories] = useState<readonly ListedRepository[]>([]);
  // Bumped as a draft is saved, to read the form again from what was saved
  const [revision, setRevision] = useState(0);
  const [failure, setFailure] = useState<string | null>(null);

  const selectedId = selection?.kind === 'task' ? selection.id : null;

  const refreshCycle = useCallback(async () => {
    try {
      setCycle(await getCycle());
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  const refreshTask = useCallback(async (id: string) => {
    try {
      const fresh = await getTask(id);
      // Ignores an answer for a task that's no longer open
      setTask((current) => (current === null || current.id === id ? fresh : current));
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  const refreshRepositories = useCallback(async () => {
    try {
      setRepositories(await getRepositories());
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  useEffect(() => {
    void refreshCycle();
    void refreshRepositories();
  }, [refreshCycle, refreshRepositories]);

  // Opens the task selected
  useEffect(() => {
    setTask(null);
    if (selectedId !== null) {
      void refreshTask(selectedId);
    }
  }, [selectedId, refreshTask]);

  // Closes a task that's no longer in the cycle, e.g. once a new cycle starts
  useEffect(() => {
    if (cycle !== null && selectedId !== null && !cycle.tasks.some(({ id }) => id === selectedId)) {
      setSelection(null);
    }
  }, [cycle, selectedId]);

  // Follows the cycle while it runs, and the task open
  const running = cycle?.state === 'running';
  useEffect(() => {
    if (!running) {
      return;
    }
    const timer = setInterval(() => void refreshCycle(), cycleInterval);
    return () => clearInterval(timer);
  }, [running, refreshCycle]);

  useEffect(() => {
    if (!running || selectedId === null) {
      return;
    }
    const timer = setInterval(() => void refreshTask(selectedId), taskInterval);
    return () => clearInterval(timer);
  }, [running, selectedId, refreshTask]);

  /** Does something, then reads the cycle and the task open again. */
  const act = async (action: () => Promise<unknown>) => {
    setFailure(null);
    try {
      await action();
    } catch (error) {
      setFailure(messageOf(error));
    }
    await refreshCycle();
    if (selectedId !== null) {
      await refreshTask(selectedId);
    }
  };

  const dependenciesOf = (id: string) =>
    cycle?.tasks.find((node) => node.id === id)?.dependsOn ?? [];

  const connect = ({ source, target }: Dependency) =>
    void act(() => setDependencies(target, [...dependenciesOf(target), source]));

  const disconnect = (dependencies: readonly Dependency[]) =>
    void act(async () => {
      const targets = new Set(dependencies.map(({ target }) => target));
      for (const target of targets) {
        const dropped = dependencies
          .filter((dependency) => dependency.target === target)
          .map(({ source }) => source);
        await setDependencies(
          target,
          dependenciesOf(target).filter((id) => !dropped.includes(id)),
        );
      }
    });

  const save = (form: TaskForm) =>
    void act(async () => {
      if (selectedId === null) {
        const id = await addTask(form);
        setSelection({ kind: 'task', id });
      } else {
        await editTask(selectedId, form);
        await refreshTask(selectedId);
        setRevision((current) => current + 1);
      }
    });

  /** Does something to the task open. */
  const onTask = (action: (id: string) => Promise<unknown>) =>
    void act(async () => {
      if (selectedId !== null) {
        await action(selectedId);
      }
    });

  /** Lists a repository, answering whether it was. */
  const listRepository = async (name: string) => {
    setFailure(null);
    try {
      await addRepository(name);
      return true;
    } catch (error) {
      setFailure(messageOf(error));
      return false;
    } finally {
      await refreshRepositories();
    }
  };

  const unlistRepository = (name: string) =>
    void (async () => {
      setFailure(null);
      try {
        await removeRepository(name);
      } catch (error) {
        setFailure(messageOf(error));
      }
      await refreshRepositories();
    })();

  const published = cycle?.tasks.filter((node) => node.stage === 'published').length ?? 0;

  return (
    <div className="app">
      <header className="topbar">
        <strong>Codefarm</strong>
        {cycle !== null && (
          <>
            <span className={`cycle-state ${cycle.state}`}>{cycleLabels[cycle.state]}</span>
            {cycle.tasks.length > 0 && (
              <span className="muted">
                {published} of {cycle.tasks.length} published
              </span>
            )}
          </>
        )}
        <span className="spacer" />
        <button type="button" onClick={() => setSelection({ kind: 'repositories' })}>
          Repositories
        </button>
        {cycle?.state === 'editing' && (
          <>
            <button type="button" onClick={() => setSelection({ kind: 'new' })}>
              Add task
            </button>
            <button
              type="button"
              className="primary"
              disabled={!cycle.tasks.some((node) => node.stage === 'draft')}
              onClick={() => void act(runCycle)}
            >
              Run cycle
            </button>
          </>
        )}
        {cycle?.state === 'running' && (
          <button type="button" onClick={() => void act(stopCycle)}>
            Stop cycle
          </button>
        )}
        {cycle?.state === 'done' && (
          <button type="button" className="primary" onClick={() => void act(nextCycle)}>
            New cycle
          </button>
        )}
      </header>
      {failure !== null && (
        <p className="failure" role="alert">
          {failure}
          <button type="button" aria-label="Dismiss" onClick={() => setFailure(null)}>
            ×
          </button>
        </p>
      )}
      <div className="workspace">
        <main className="canvas">
          {cycle !== null && cycle.tasks.length > 0 ? (
            <Graph
              cycle={cycle}
              selectedId={selectedId}
              editable={cycle.state === 'editing'}
              panelOpen={selection !== null}
              onSelect={(id) => setSelection(id === null ? null : { kind: 'task', id })}
              onConnect={connect}
              onDisconnect={disconnect}
            />
          ) : (
            cycle !== null && (
              <p className="empty muted">
                {cycle.state === 'editing'
                  ? 'Add a task to start the cycle’s graph.'
                  : 'This cycle has no tasks.'}
              </p>
            )
          )}
        </main>
        {selection !== null && (
          <aside className="panel">
            <button
              type="button"
              className="close"
              aria-label="Close"
              onClick={() => setSelection(null)}
            >
              ×
            </button>
            {selection.kind === 'repositories' ? (
              <Repositories
                repositories={repositories}
                onAdd={listRepository}
                onRemove={unlistRepository}
              />
            ) : selection.kind === 'new' ? (
              <TaskEditor
                key="new"
                task={null}
                tasks={cycle?.tasks ?? []}
                repositories={repositories}
                onSave={save}
                onDelete={() => setSelection(null)}
                onDependOn={() => undefined}
                onDropDependency={() => undefined}
              />
            ) : task === null ? null : task.stage === 'draft' && cycle?.state === 'editing' ? (
              <TaskEditor
                key={`${task.id}:${revision}`}
                task={task}
                tasks={cycle.tasks}
                repositories={repositories}
                onSave={save}
                onDelete={() =>
                  void act(async () => {
                    await deleteTask(task.id);
                    setSelection(null);
                  })
                }
                onDependOn={(id) => connect({ source: id, target: task.id })}
                onDropDependency={(id) => disconnect([{ source: id, target: task.id }])}
              />
            ) : (
              <TaskRun
                key={task.id}
                task={task}
                onOpen={(id) => setSelection({ kind: 'task', id })}
                onApprove={() => onTask(approve)}
                onSend={(content) => onTask((id) => sendFeedback(id, content))}
                onRetry={() => onTask(retry)}
                onStop={() => onTask(cancel)}
              />
            )}
          </aside>
        )}
      </div>
    </div>
  );
}
