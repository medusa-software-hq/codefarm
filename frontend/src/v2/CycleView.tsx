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
import {
  type Column,
  type Status,
  columnOf,
  columns,
  cycleStateLabels,
  shortName,
  statusOf,
} from './model.ts';
import { Popover, Tip } from './Tip.tsx';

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
          <RunControl
            cycle={cycle}
            total={total}
            onRun={() => void act(() => runCycle(cycle.id))}
            onStop={() => void act(() => stopCycle(cycle.id))}
          />
          <h1>Cycle {cycle.number}</h1>
          <Tip title={stateTips[cycle.state].title} text={stateTips[cycle.state].text}>
            <span className={`v2-chip v2-state-chip ${cycle.state}`}>
              {cycleStateLabels[cycle.state]}
            </span>
          </Tip>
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
          {(cycle.state === 'editing' || cycle.state === 'done') && (
            <Popover
              open={confirmNext}
              onClose={() => setConfirmNext(false)}
              anchor={
                <Tip
                  align="end"
                  title="Close cycle"
                  text={`Cycle ${cycle.number} becomes history, and the next one becomes current.`}
                >
                  <button
                    className={cycle.state === 'done' ? 'primary' : ''}
                    onClick={() =>
                      unfinished > 0
                        ? setConfirmNext(true)
                        : void act(async () => onNavigate({ page: 'cycle', id: await nextCycle() }))
                    }
                  >
                    Close cycle
                  </button>
                </Tip>
              }
            >
              <span className="v2-popover-title">Close cycle {cycle.number}?</span>
              <span className="v2-popover-text">
                {unfinished} task{unfinished === 1 ? ' isn’t' : 's aren’t'} published. Closing
                leaves {unfinished === 1 ? 'it' : 'them'} behind as unfinished, in history. The next
                cycle becomes current.
              </span>
              <span className="v2-popover-actions">
                <button onClick={() => setConfirmNext(false)}>Cancel</button>
                <button
                  className="danger-solid"
                  onClick={() =>
                    void act(async () => {
                      setConfirmNext(false);
                      onNavigate({ page: 'cycle', id: await nextCycle() });
                    })
                  }
                >
                  Close anyway
                </button>
              </span>
            </Popover>
          )}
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

      <div className="v2-toolbar">
        <div className="v2-segmented" role="tablist">
          {(['graph', 'board', 'list'] as const).map((value, index) => (
            <Tip key={value} up={false} text={`${viewTips[value]} · press ${index + 1}`}>
              <button className={mode === value ? 'active' : ''} onClick={() => onMode(value)}>
                {value[0]!.toUpperCase() + value.slice(1)}
              </button>
            </Tip>
          ))}
        </div>
        <input
          className="v2-filter"
          placeholder="Filter by title or repository"
          value={filter}
          onChange={(event) => setFilter(event.target.value)}
        />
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
        <Board
          rows={rows}
          titles={titles}
          selected={selected}
          onSelect={onSelect}
          compose={<NewTaskButton cycle={cycle} onCompose={onCompose} />}
        />
      ) : mode === 'list' ? (
        <List
          rows={rows}
          titles={titles}
          selected={selected}
          onSelect={onSelect}
          compose={<NewTaskButton cycle={cycle} onCompose={onCompose} />}
        />
      ) : (
        <div className="v2-graph">
          <div className="v2-graph-float">
            <NewTaskButton cycle={cycle} onCompose={onCompose} floating />
          </div>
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

const stateTips: Record<Cycle['state'], { title: string; text: string }> = {
  editing: {
    title: 'Planning',
    text: 'The current cycle, not running: add, change and connect tasks, then run it.',
  },
  running: {
    title: 'Running',
    text: 'Agents work on tasks as their dependencies are published. The graph is frozen until you stop it.',
  },
  done: {
    title: 'Done',
    text: 'Every task is published. Close the cycle to move on to the next.',
  },
  draft: {
    title: 'Draft',
    text: 'A plan for later: it becomes current once the cycle before it is closed.',
  },
  past: {
    title: 'History',
    text: 'Closed: kept as it was, with any task that wasn’t published left unfinished.',
  },
};

const viewTips = {
  graph: 'Tasks and their dependencies',
  board: 'Grouped by what they need',
  list: 'Dense, grouped the same way',
} as const;

/**
 * Runs or stops the current cycle: one round button, as a media player's play and stop, of a fixed
 * size so switching doesn't move anything.
 */
function RunControl({
  cycle,
  total,
  onRun,
  onStop,
}: {
  readonly cycle: Cycle;
  readonly total: number;
  readonly onRun: () => void;
  readonly onStop: () => void;
}) {
  if (cycle.state === 'running') {
    return (
      <Tip
        title="Stop"
        text="Stops the jobs that are running. Tasks that weren’t published go back to drafts, to edit."
      >
        <button className="v2-transport stop" onClick={onStop} aria-label="Stop">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <rect x="7" y="7" width="10" height="10" rx="1.5" />
          </svg>
        </button>
      </Tip>
    );
  }
  const canRun = cycle.state === 'editing' && total > 0;
  return (
    <Tip
      title="Run"
      text={
        cycle.state === 'editing'
          ? total === 0
            ? 'Add a task first.'
            : 'Starts agents on the tasks that depend on nothing unpublished; the rest follow as their dependencies are published.'
          : cycle.state === 'done'
            ? 'Every task is published: nothing left to run.'
            : cycle.state === 'draft'
              ? 'Only the current cycle runs. This one becomes current once the one before is closed.'
              : 'This cycle is closed.'
      }
    >
      <button className="v2-transport run" onClick={onRun} disabled={!canRun} aria-label="Run">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M9 6.5v11a1 1 0 0 0 1.5.86l8.6-5.5a1 1 0 0 0 0-1.72l-8.6-5.5A1 1 0 0 0 9 6.5z" />
        </svg>
      </button>
    </Tip>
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

/** Puts the tasks that need the person first, and the reviews that are theirs above the AI's. */
function columnRows(rows: readonly Row[], column: Column): readonly Row[] {
  const rank = ({ node, status }: Row) =>
    (node.stage === 'human_review' ? 0 : 2) + (status.lane === 'attention' ? 0 : 1);
  return rows
    .filter((row) => columnOf(row.node.stage) === column)
    .sort((a, b) => rank(a) - rank(b));
}

const composeTips: Record<Cycle['state'], string> = {
  editing: 'Describe a new task · press c',
  draft: 'Describe a new task · press c',
  running: 'Stop the cycle to add tasks',
  done: 'Close the cycle and plan tasks in the next one',
  past: 'A past cycle: plan new tasks in the current or next one',
};

function NewTaskButton({
  cycle,
  onCompose,
  floating = false,
}: {
  readonly cycle: Cycle;
  readonly onCompose: () => void;
  readonly floating?: boolean;
}) {
  const editable = cycle.state === 'editing' || cycle.state === 'draft';
  return (
    <Tip text={composeTips[cycle.state]} up={!floating} align="end">
      <button
        className={`v2-new-task${floating ? ' floating' : ''}`}
        disabled={!editable}
        onClick={onCompose}
      >
        + New task
      </button>
    </Tip>
  );
}

function Board({
  rows,
  titles,
  selected,
  onSelect,
  compose,
}: {
  readonly rows: readonly Row[];
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
  readonly compose: React.ReactNode;
}) {
  return (
    <div className="v2-board">
      {columns.map((column) => {
        const columnTasks = columnRows(rows, column.id);
        return (
          <section key={column.id} className={`v2-lane ${column.id}`}>
            <header>
              <span>{column.label}</span>
              <span className="v2-count">{columnTasks.length}</span>
              {column.id === 'planned' && (
                <>
                  <span className="v2-spacer" />
                  {compose}
                </>
              )}
            </header>
            <div className="v2-lane-hint">{column.hint}</div>
            <div className="v2-lane-cards">
              {columnTasks.map(({ node, task, status }, index) => {
                const yours = node.stage === 'human_review';
                const firstOther =
                  column.id === 'reviewing' &&
                  !yours &&
                  index > 0 &&
                  columnTasks[index - 1]!.node.stage === 'human_review';
                return (
                  <div key={node.id} className="v2-card-slot">
                    {column.id === 'reviewing' && yours && index === 0 && (
                      <div className="v2-lane-sub you">In your review</div>
                    )}
                    {(firstOther || (column.id === 'reviewing' && !yours && index === 0)) && (
                      <div className="v2-lane-sub">With the AI reviewer</div>
                    )}
                    <button
                      className={`v2-card${selected === node.id ? ' selected' : ''}${
                        status.lane === 'attention' ? ' attention' : ''
                      }`}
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
                  </div>
                );
              })}
              {columnTasks.length === 0 && <div className="v2-lane-empty">Nothing here</div>}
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
  compose,
}: {
  readonly rows: readonly Row[];
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
  readonly compose: React.ReactNode;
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
        {columns.map((column) => {
          const laneRows = columnRows(rows, column.id);
          if (laneRows.length === 0 && column.id !== 'planned') {
            return null;
          }
          return (
            <tbody key={column.id}>
              <tr className="v2-list-group">
                <td colSpan={5}>
                  <div className="v2-list-group-head">
                    {column.label} <span className="v2-count">{laneRows.length}</span>
                    {column.id === 'planned' && (
                      <>
                        <span className="v2-spacer" />
                        {compose}
                      </>
                    )}
                  </div>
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
