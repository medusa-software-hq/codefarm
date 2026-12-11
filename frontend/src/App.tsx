import './App.css';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  type Cycle,
  type CycleSummary,
  type ListedRepository,
  type Task,
  type TaskForm,
  addRepository,
  addTask,
  approve,
  cancel,
  createCycle,
  deleteCycle,
  deleteTask,
  editTask,
  getCycle,
  getRepositories,
  getTask,
  isCurrent,
  isEditable,
  listCycles,
  nextCycle,
  removeRepository,
  retry,
  runCycle,
  sendFeedback,
  setDependencies,
  stopCycle,
} from './api.ts';
import { ApiKeys } from './ApiKeys.tsx';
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
 * What's open in the side panel: a task of the cycle, a new task being written, the repositories,
 * the person's API keys, or nothing.
 */
type Selection =
  | { readonly kind: 'task'; readonly id: string }
  | { readonly kind: 'new' }
  | { readonly kind: 'repositories' }
  | { readonly kind: 'api-keys' }
  | null;

const cycleLabels = {
  past: 'Past',
  editing: 'Current · editing',
  running: 'Current · running',
  done: 'Current · done',
  draft: 'Draft',
} as const;

/**
 * The person's sequence of cycles, and the one they look at as a graph of its tasks. A draft cycle,
 * or the current one while it's edited, has tasks they add, connect, and edit in the side panel.
 * They run the current cycle, which the service's worker does, each job in a sandbox of its own,
 * and the side panel follows the task selected as it runs. Once it's not running, they start the
 * next cycle.
 */
export function App() {
  const [cycles, setCycles] = useState<readonly CycleSummary[]>([]);
  const [viewedId, setViewedId] = useState<string | null>(null);
  const [cycle, setCycle] = useState<Cycle | null>(null);
  const [selection, setSelection] = useState<Selection>(null);
  const [repositories, setRepositories] = useState<readonly ListedRepository[]>([]);
  const [task, setTask] = useState<Task | null>(null);
  // Bumped as a draft is saved, to read the form again from what was saved
  const [revision, setRevision] = useState(0);
  const [failure, setFailure] = useState<string | null>(null);
  const [confirmingNext, setConfirmingNext] = useState(false);

  const selectedId = selection?.kind === 'task' ? selection.id : null;
  // What's seen as answers come, so an answer about anything else is ignored
  const viewedRef = useRef(viewedId);
  viewedRef.current = viewedId;
  const selectedRef = useRef(selectedId);
  selectedRef.current = selectedId;
  const current = cycles.find((summary) => isCurrent(summary.state));

  const refreshCycles = useCallback(async () => {
    try {
      const fresh = await listCycles();
      setCycles(fresh);
      // Shows the current cycle at first, and once the one seen is gone
      setViewedId((viewed) =>
        viewed !== null && fresh.some(({ id }) => id === viewed)
          ? viewed
          : (fresh.find((summary) => isCurrent(summary.state))?.id ?? null),
      );
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  const refreshCycle = useCallback(async (id: string) => {
    try {
      const fresh = await getCycle(id);
      if (viewedRef.current === id) {
        setCycle(fresh);
      }
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  const refreshTask = useCallback(async (id: string) => {
    try {
      const fresh = await getTask(id);
      if (selectedRef.current === id) {
        setTask(fresh);
      }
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
    void refreshCycles();
    void refreshRepositories();
  }, [refreshCycles, refreshRepositories]);

  // Shows the cycle chosen
  useEffect(() => {
    setCycle(null);
    setSelection(null);
    if (viewedId !== null) {
      void refreshCycle(viewedId);
    }
  }, [viewedId, refreshCycle]);

  // Opens the task selected
  useEffect(() => {
    setTask(null);
    if (selectedId !== null) {
      void refreshTask(selectedId);
    }
  }, [selectedId, refreshTask]);

  // Closes a task that's no longer in the cycle
  useEffect(() => {
    if (cycle !== null && selectedId !== null && !cycle.tasks.some(({ id }) => id === selectedId)) {
      setSelection(null);
    }
  }, [cycle, selectedId]);

  // Follows the cycle seen while it runs, and the task open
  const running = cycle?.state === 'running';
  useEffect(() => {
    if (!running || viewedId === null) {
      return;
    }
    const timer = setInterval(() => {
      void refreshCycle(viewedId);
      void refreshCycles();
    }, cycleInterval);
    return () => clearInterval(timer);
  }, [running, viewedId, refreshCycle, refreshCycles]);

  useEffect(() => {
    if (!running || selectedId === null) {
      return;
    }
    const timer = setInterval(() => void refreshTask(selectedId), taskInterval);
    return () => clearInterval(timer);
  }, [running, selectedId, refreshTask]);

  /** Does something, then reads the cycles, the cycle seen and the task open again. */
  const act = async (action: () => Promise<unknown>) => {
    setFailure(null);
    try {
      await action();
    } catch (error) {
      setFailure(messageOf(error));
    }
    await refreshCycles();
    if (viewedId !== null) {
      await refreshCycle(viewedId);
    }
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
        if (viewedId !== null) {
          const id = await addTask(viewedId, form);
          setSelection({ kind: 'task', id });
        }
      } else {
        await editTask(selectedId, form);
        await refreshTask(selectedId);
        setRevision((count) => count + 1);
      }
    });

  /** Does something to the task open. */
  const onTask = (action: (id: string) => Promise<unknown>) =>
    void act(async () => {
      if (selectedId !== null) {
        await action(selectedId);
      }
    });

  /** Does something to the cycle seen. */
  const onCycle = (action: (id: string) => Promise<unknown>) =>
    void act(async () => {
      if (viewedId !== null) {
        await action(viewedId);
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

  const startNext = () =>
    void act(async () => {
      setConfirmingNext(false);
      setViewedId(await nextCycle());
    });

  const plan = () =>
    void act(async () => {
      setViewedId(await createCycle());
    });

  const remove = () =>
    void act(async () => {
      if (viewedId !== null) {
        await deleteCycle(viewedId);
        setViewedId(current?.id ?? null);
      }
    });

  const editable = cycle !== null && isEditable(cycle.state);
  // What the side panel shows that isn't about the cycle seen
  const panelWithoutCycle = selection?.kind === 'repositories' || selection?.kind === 'api-keys';

  return (
    <div className="app">
      <header className="topbar">
        <strong>Codefarm</strong>
        <nav className="cycles" aria-label="Cycles">
          {cycles.map((summary) => (
            <button
              key={summary.id}
              type="button"
              className={`cycle-tab ${isCurrent(summary.state) ? 'current' : summary.state}${
                summary.id === viewedId ? ' viewed' : ''
              }`}
              title={`${cycleLabels[summary.state]}: ${summary.published} of ${summary.tasks} published`}
              onClick={() => setViewedId(summary.id)}
            >
              Cycle {summary.number}
            </button>
          ))}
          <button type="button" className="cycle-tab plan" title="Plan a cycle" onClick={plan}>
            +
          </button>
        </nav>
        <span className="spacer" />
        <button type="button" onClick={() => setSelection({ kind: 'repositories' })}>
          Repositories
        </button>
        <button type="button" onClick={() => setSelection({ kind: 'api-keys' })}>
          API keys
        </button>
        {cycle !== null && (
          <>
            <span className={`cycle-state ${cycle.state}`}>{cycleLabels[cycle.state]}</span>
            {editable && (
              <button type="button" onClick={() => setSelection({ kind: 'new' })}>
                Add task
              </button>
            )}
            {cycle.state === 'draft' && (
              <button type="button" className="danger" onClick={remove}>
                Delete cycle
              </button>
            )}
            {cycle.state === 'editing' && (
              <button
                type="button"
                className="primary"
                disabled={!cycle.tasks.some((node) => node.stage === 'draft')}
                onClick={() => onCycle(runCycle)}
              >
                Run cycle
              </button>
            )}
            {cycle.state === 'running' && (
              <button type="button" onClick={() => onCycle(stopCycle)}>
                Stop cycle
              </button>
            )}
            {(cycle.state === 'editing' || cycle.state === 'done') && (
              <button
                type="button"
                className={cycle.state === 'done' ? 'primary' : ''}
                onClick={() => (cycle.state === 'done' ? startNext() : setConfirmingNext(true))}
              >
                Start next cycle
              </button>
            )}
          </>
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
      {confirmingNext && cycle !== null && (
        <ConfirmNext
          cycle={cycle}
          onConfirm={startNext}
          onCancel={() => setConfirmingNext(false)}
        />
      )}
      <div className="workspace">
        <main className="canvas">
          {cycle !== null && cycle.tasks.length > 0 ? (
            <Graph
              cycle={cycle}
              selectedId={selectedId}
              panelOpen={selection !== null}
              onSelect={(id) => setSelection(id === null ? null : { kind: 'task', id })}
              onConnect={connect}
              onDisconnect={disconnect}
            />
          ) : (
            cycle !== null && (
              <p className="empty muted">
                {editable ? 'Add a task to start the cycle’s graph.' : 'This cycle has no tasks.'}
              </p>
            )
          )}
        </main>
        {selection !== null && (cycle !== null || panelWithoutCycle) && (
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
            ) : selection.kind === 'api-keys' ? (
              <ApiKeys onFailure={setFailure} />
            ) : cycle === null ? null : selection.kind === 'new' ? (
              <TaskEditor
                key="new"
                task={null}
                tasks={cycle.tasks}
                repositories={repositories}
                onSave={save}
                onDelete={() => setSelection(null)}
                onDependOn={() => undefined}
                onDropDependency={() => undefined}
              />
            ) : task === null ? null : task.stage === 'draft' && editable ? (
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
                cycle={cycle.state}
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

/**
 * Asks whether to start the next cycle though the current one isn't complete, leaving its tasks
 * that weren't published in it, unfinished.
 */
function ConfirmNext({
  cycle,
  onConfirm,
  onCancel,
}: {
  readonly cycle: Cycle;
  readonly onConfirm: () => void;
  readonly onCancel: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    dialog.current?.showModal();
  }, []);

  const unfinished = cycle.tasks.filter((node) => node.stage !== 'published').length;
  return (
    <dialog ref={dialog} className="confirm" onClose={onCancel}>
      <h2>Cycle {cycle.number} isn’t complete</h2>
      <p>
        {unfinished === 1
          ? '1 of its tasks wasn’t published.'
          : `${unfinished} of its tasks weren’t published.`}{' '}
        They stay in it, unfinished, once the next cycle starts.
      </p>
      <div className="editor-actions">
        <button type="button" onClick={onCancel}>
          Cancel
        </button>
        <button type="button" className="primary" onClick={onConfirm}>
          Start the next cycle anyway
        </button>
      </div>
    </dialog>
  );
}
