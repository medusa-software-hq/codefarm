import './CycleView.css';
import { useState } from 'react';
import {
  type Cycle,
  type CycleState,
  type CycleSummary,
  isEditable,
  setDependencies,
} from '../api.ts';
import { type View, views } from '../app/route.ts';
import { statusOf } from '../model/status.ts';
import { Skeleton } from '../ui/Skeleton.tsx';
import { Tip } from '../ui/Tip.tsx';
import { Board, type Row } from './Board.tsx';
import { CycleHeader } from './CycleHeader.tsx';
import { Graph } from './Graph.tsx';
import { List } from './List.tsx';

const viewTips: Record<View, string> = {
  graph: 'Tasks and their dependencies',
  board: 'Grouped by where they are',
  list: 'Dense, grouped the same way',
};

const newTaskTips: Record<CycleState, string> = {
  editing: 'Describe a new task · press c',
  draft: 'Describe a new task · press c',
  running: 'Stop the cycle to add tasks',
  done: 'Close the cycle and plan tasks in the next one',
  past: 'A past cycle: plan new tasks in the current or next one',
};

/**
 * A cycle: its header, with its progress and what moves it on, and its tasks as a board, a dense
 * list, or the graph of their dependencies. While its tasks are read, it shows what the list of
 * cycles says of it, with placeholders for the tasks.
 */
export function CycleView({
  cycle,
  summary,
  view,
  selected,
  onView,
  onSelect,
  onNewTask,
  act,
}: {
  /** The cycle, or null while it's first read. */
  readonly cycle: Cycle | null;
  readonly summary: CycleSummary;
  readonly view: View;
  readonly selected: string | null;
  readonly onView: (view: View) => void;
  readonly onSelect: (task: string | null) => void;
  readonly onNewTask: () => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [filter, setFilter] = useState('');
  const state = cycle?.state ?? summary.state;
  const needle = filter.trim().toLowerCase();
  const rows: readonly Row[] = (cycle?.tasks ?? [])
    .filter(
      (node) =>
        needle === '' ||
        node.title.toLowerCase().includes(needle) ||
        node.repositories.some((name) => name.toLowerCase().includes(needle)),
    )
    .map((node) => ({ node, status: statusOf(node.stage, node.state, state) }));
  const titles = new Map(cycle?.tasks.map((node) => [node.id, node.title]));
  const loading = cycle === null ? Math.max(1, Math.min(summary.tasks, 6)) : 0;

  const newTask = (floating = false) => (
    <Tip text={newTaskTips[state]} placement={floating ? 'bottom-end' : 'top-end'}>
      <button
        className={`new-task${floating ? ' floating' : ''}`}
        disabled={!isEditable(state)}
        onClick={onNewTask}
      >
        + New task
      </button>
    </Tip>
  );

  const setDependenciesOf = (
    target: string,
    change: (dependsOn: readonly string[]) => string[],
  ) => {
    const node = cycle?.tasks.find(({ id }) => id === target);
    return node === undefined ? Promise.resolve() : setDependencies(target, change(node.dependsOn));
  };

  return (
    <div className="cycle">
      <CycleHeader cycle={cycle ?? summary} summary={summary} act={act} />

      <div className="cycle-toolbar">
        <div className="segmented" role="tablist">
          {views.map((value, index) => (
            <Tip key={value} text={`${viewTips[value]} · press ${index + 1}`}>
              <button
                role="tab"
                aria-selected={view === value}
                className={view === value ? 'active' : ''}
                onClick={() => onView(value)}
              >
                {value[0]!.toUpperCase() + value.slice(1)}
              </button>
            </Tip>
          ))}
        </div>
        {view !== 'graph' && (
          <input
            className="cycle-filter"
            placeholder="Filter by title or repository"
            value={filter}
            onChange={(event) => setFilter(event.target.value)}
          />
        )}
      </div>

      {cycle !== null && cycle.tasks.length === 0 ? (
        <div className="empty">
          <p>No tasks yet.</p>
          {isEditable(state) && (
            <button className="primary" onClick={onNewTask}>
              Describe the first task
            </button>
          )}
        </div>
      ) : view === 'board' ? (
        <Board
          rows={rows}
          loading={loading}
          titles={titles}
          selected={selected}
          onSelect={onSelect}
          newTask={newTask()}
        />
      ) : view === 'list' ? (
        <List
          rows={rows}
          loading={loading}
          titles={titles}
          selected={selected}
          onSelect={onSelect}
          newTask={newTask()}
        />
      ) : cycle === null ? (
        <div className="cycle-graph waiting">
          <Skeleton width={180} height={52} />
          <Skeleton width={180} height={52} />
          <Skeleton width={180} height={52} />
        </div>
      ) : (
        <div className="cycle-graph">
          <div className="cycle-graph-new-task">{newTask(true)}</div>
          <Graph
            key={cycle.id}
            cycle={cycle}
            selectedId={selected}
            panelOpen={selected !== null}
            onSelect={onSelect}
            onConnect={({ source, target }) =>
              void act(() => setDependenciesOf(target, (dependsOn) => [...dependsOn, source]))
            }
            onDisconnect={(removed) =>
              void act(async () => {
                for (const { source, target } of removed) {
                  await setDependenciesOf(target, (dependsOn) =>
                    dependsOn.filter((id) => id !== source),
                  );
                }
              })
            }
          />
        </div>
      )}
    </div>
  );
}
