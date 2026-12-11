import { useEffect, useMemo, useState } from 'react';
import {
  type Cycle,
  type CycleSummary,
  type Task,
  deleteCycle,
  getTask,
  nextCycle,
  runCycle,
  setDependencies,
  stopCycle,
} from '../api.ts';
import { Graph } from '../Graph.tsx';
import type { Route } from './App.tsx';
import { type Lane, type Status, cycleStateLabels, lanes, shortName, statusOf } from './model.ts';

export type ViewMode = 'board' | 'list' | 'graph';

/** Every task of a cycle in full, read again as the cycle changes, for cards that say more. */
export function useTasks(cycle: Cycle | null): ReadonlyMap<string, Task> {
  const [tasks, setTasks] = useState<ReadonlyMap<string, Task>>(new Map());
  const key = JSON.stringify(cycle?.tasks ?? []);
  useEffect(() => {
    if (cycle === null) {
      return;
    }
    let live = true;
    void Promise.all(cycle.tasks.map((task) => getTask(task.id))).then((fresh) => {
      if (live) {
        setTasks(new Map(fresh.map((task) => [task.id, task])));
      }
    });
    return () => {
      live = false;
    };
    // Reads again on every poll while something runs, to follow its step
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, cycle]);
  return tasks;
}

/** What a running task is doing right now, in a few words. */
export function liveLine(task: Task | undefined): string | null {
  const job = task?.jobs.at(-1);
  if (job === undefined || (job.state !== 'running' && job.state !== 'queued')) {
    return null;
  }
  if (job.state === 'queued') {
    return 'Queued';
  }
  if (job.step) {
    return `${job.step}…`;
  }
  if (job.partial) {
    return job.partial.split('\n').at(-1)!.slice(-80);
  }
  const last = job.messages.at(-1);
  const call = last?.tool_calls?.at(-1);
  if (call !== undefined) {
    try {
      const args = JSON.parse(call.function.arguments) as Record<string, string>;
      return `${call.function.name} ${args['command'] ?? args['path'] ?? ''}`.trim();
    } catch {
      return call.function.name;
    }
  }
  return 'Thinking…';
}

/**
 * A cycle: its header with progress and the one action that moves it on, and its tasks as a board
 * grouped by what they need, a dense list, or the dependency graph.
 */
export function CycleView({
  cycle,
  summary,
  mode,
  selected,
  onMode,
  onSelect,
  onCompose,
  onChanged,
  onNavigate,
  onError,
}: {
  readonly cycle: Cycle;
  readonly summary: CycleSummary | undefined;
  readonly mode: ViewMode;
  readonly selected: string | null;
  readonly onMode: (mode: ViewMode) => void;
  readonly onSelect: (id: string | null) => void;
  readonly onCompose: () => void;
  readonly onChanged: () => Promise<void>;
  readonly onNavigate: (route: Route) => void;
  readonly onError: (error: unknown) => void;
}) {
  const tasks = useTasks(cycle);
  const [filter, setFilter] = useState('');
  const [confirmNext, setConfirmNext] = useState(false);
  const editable = cycle.state === 'editing' || cycle.state === 'draft';

  const rows = useMemo(() => {
    const needle = filter.trim().toLowerCase();
    return cycle.tasks
      .map((node) => ({
        node,
        task: tasks.get(node.id),
        status: statusOf(node.stage, node.state, cycle.state),
      }))
      .filter(
        ({ node, task }) =>
          needle === '' ||
          node.title.toLowerCase().includes(needle) ||
          task?.repositories.some((repository) => repository.name.toLowerCase().includes(needle)),
      );
  }, [cycle, tasks, filter]);

  const titles = new Map(cycle.tasks.map((task) => [task.id, task.title]));
  const published = summary?.published ?? 0;
  const total = cycle.tasks.length;

  const act = async (action: () => Promise<unknown>) => {
    try {
      await action();
      await onChanged();
    } catch (error) {
      onError(error);
    }
  };

  const unfinished = total - published;

  return (
    <div className="v2-cycle">
      <header className="v2-cycle-header">
        <div className="v2-cycle-title">
          <h1>Cycle {cycle.number}</h1>
          <span className={`v2-chip ${cycle.state}`}>{cycleStateLabels[cycle.state]}</span>
          {total > 0 && (
            <span className="v2-cycle-progress">
              <span className="v2-progress wide">
                <span style={{ width: `${(100 * published) / total}%` }} />
              </span>
              {published} of {total} published
            </span>
          )}
        </div>
        <div className="v2-cycle-actions">
          {cycle.state === 'editing' && (
            <button
              className="primary"
              disabled={total === 0}
              title={
                total === 0 ? 'Add a task first' : 'Start agents on tasks with no dependencies'
              }
              onClick={() => void act(() => runCycle(cycle.id))}
            >
              ▶ Run cycle
            </button>
          )}
          {cycle.state === 'running' && (
            <button onClick={() => void act(() => stopCycle(cycle.id))}>■ Stop</button>
          )}
          {(cycle.state === 'editing' || cycle.state === 'done') &&
            (confirmNext && unfinished > 0 ? (
              <span className="v2-confirm">
                {unfinished} unfinished task{unfinished === 1 ? '' : 's'} will stay behind.
                <button
                  className="danger"
                  onClick={() =>
                    void act(async () => {
                      setConfirmNext(false);
                      onNavigate({ page: 'cycle', id: await nextCycle() });
                    })
                  }
                >
                  Start next anyway
                </button>
                <button onClick={() => setConfirmNext(false)}>Cancel</button>
              </span>
            ) : (
              <button
                className={cycle.state === 'done' ? 'primary' : ''}
                onClick={() =>
                  unfinished > 0
                    ? setConfirmNext(true)
                    : void act(async () => onNavigate({ page: 'cycle', id: await nextCycle() }))
                }
              >
                Start next cycle →
              </button>
            ))}
          {cycle.state === 'draft' && (
            <button
              className="danger"
              onClick={() =>
                void act(async () => {
                  await deleteCycle(cycle.id);
                  onNavigate({ page: 'inbox' });
                })
              }
            >
              Delete draft
            </button>
          )}
        </div>
      </header>

      {cycle.state === 'past' && (
        <div className="v2-banner">
          This cycle is over; it's kept as it was when the next one started.
        </div>
      )}
      {cycle.state === 'draft' && (
        <div className="v2-banner">
          A plan for later. It becomes current when you start the next cycle.
        </div>
      )}

      <div className="v2-toolbar">
        <div className="v2-segmented" role="tablist">
          {(['board', 'list', 'graph'] as const).map((value, index) => (
            <button
              key={value}
              className={mode === value ? 'active' : ''}
              onClick={() => onMode(value)}
              title={`${value} (${index + 1})`}
            >
              {value[0]!.toUpperCase() + value.slice(1)}
            </button>
          ))}
        </div>
        <input
          className="v2-filter"
          placeholder="Filter by title or repository"
          value={filter}
          onChange={(event) => setFilter(event.target.value)}
        />
        <div className="v2-spacer" />
        {editable && (
          <button className="primary" onClick={onCompose} title="New task (c)">
            + New task
          </button>
        )}
      </div>

      {total === 0 ? (
        <div className="v2-empty">
          <p>No tasks yet.</p>
          {editable && (
            <button className="primary" onClick={onCompose}>
              Describe the first task
            </button>
          )}
        </div>
      ) : mode === 'board' ? (
        <Board rows={rows} titles={titles} selected={selected} onSelect={onSelect} />
      ) : mode === 'list' ? (
        <List rows={rows} titles={titles} selected={selected} onSelect={onSelect} />
      ) : (
        <div className="v2-graph">
          <Graph
            cycle={cycle}
            selectedId={selected}
            panelOpen={selected !== null}
            onSelect={onSelect}
            onConnect={({ source, target }) => {
              const node = cycle.tasks.find(({ id }) => id === target);
              if (node !== undefined) {
                void act(() => setDependencies(target, [...node.dependsOn, source]));
              }
            }}
            onDisconnect={(removed) =>
              void act(async () => {
                for (const { source, target } of removed) {
                  const node = cycle.tasks.find(({ id }) => id === target);
                  if (node !== undefined) {
                    await setDependencies(
                      target,
                      node.dependsOn.filter((id) => id !== source),
                    );
                  }
                }
              })
            }
          />
        </div>
      )}
    </div>
  );
}

type Row = {
  readonly node: Cycle['tasks'][number];
  readonly task: Task | undefined;
  readonly status: Status;
};

function Dot({ status }: { readonly status: Status }) {
  return <span className={`v2-dot ${status.tone}`} />;
}

function Repos({ task }: { readonly task: Task | undefined }) {
  return (
    <span className="v2-repos">
      {task?.repositories.map((repository) => (
        <span key={repository.name} className="v2-repo" title={repository.name}>
          {shortName(repository.name)}
        </span>
      ))}
    </span>
  );
}

function Board({
  rows,
  titles,
  selected,
  onSelect,
}: {
  readonly rows: readonly Row[];
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
}) {
  const byLane = (lane: Lane) => rows.filter((row) => row.status.lane === lane);
  const shown = lanes.filter(
    ({ id }) => byLane(id).length > 0 || id === 'attention' || id === 'moving',
  );
  return (
    <div className="v2-board">
      {shown.map((lane) => {
        const laneRows = byLane(lane.id);
        return (
          <section key={lane.id} className={`v2-lane ${lane.id}`}>
            <header>
              <span>{lane.label}</span>
              <span className="v2-count">{laneRows.length}</span>
            </header>
            <div className="v2-lane-hint">{lane.hint}</div>
            <div className="v2-lane-cards">
              {laneRows.map(({ node, task, status }) => (
                <button
                  key={node.id}
                  className={`v2-card${selected === node.id ? ' selected' : ''}`}
                  onClick={() => onSelect(node.id)}
                >
                  <div className="v2-card-title">{node.title}</div>
                  <div className={`v2-card-status ${status.tone}`}>
                    <Dot status={status} />
                    {status.label}
                  </div>
                  {status.lane === 'moving' && liveLine(task) !== null && (
                    <div className="v2-card-live">{liveLine(task)}</div>
                  )}
                  {status.lane === 'blocked' && (
                    <div className="v2-card-after">
                      after{' '}
                      {node.dependsOn
                        .map((id) => titles.get(id))
                        .filter(Boolean)
                        .join(', ')}
                    </div>
                  )}
                  <Repos task={task} />
                </button>
              ))}
              {laneRows.length === 0 && <div className="v2-lane-empty">Nothing here</div>}
            </div>
          </section>
        );
      })}
    </div>
  );
}

function List({
  rows,
  titles,
  selected,
  onSelect,
}: {
  readonly rows: readonly Row[];
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
}) {
  return (
    <div className="v2-list">
      <table>
        <thead>
          <tr>
            <th>Task</th>
            <th>Status</th>
            <th>Repositories</th>
            <th>Depends on</th>
            <th>Now</th>
          </tr>
        </thead>
        {lanes.map((lane) => {
          const laneRows = rows.filter((row) => row.status.lane === lane.id);
          if (laneRows.length === 0) {
            return null;
          }
          return (
            <tbody key={lane.id}>
              <tr className="v2-list-group">
                <td colSpan={5}>
                  {lane.label} <span className="v2-count">{laneRows.length}</span>
                </td>
              </tr>
              {laneRows.map(({ node, task, status }) => (
                <tr
                  key={node.id}
                  className={selected === node.id ? 'selected' : ''}
                  onClick={() => onSelect(node.id)}
                >
                  <td className="v2-list-title">{node.title}</td>
                  <td>
                    <span className={`v2-card-status ${status.tone}`}>
                      <Dot status={status} />
                      {status.label}
                    </span>
                  </td>
                  <td>
                    <Repos task={task} />
                  </td>
                  <td className="v2-muted">
                    {node.dependsOn
                      .map((id) => titles.get(id))
                      .filter(Boolean)
                      .join(', ') || '—'}
                  </td>
                  <td className="v2-muted v2-list-live">{liveLine(task) ?? ''}</td>
                </tr>
              ))}
            </tbody>
          );
        })}
      </table>
    </div>
  );
}
