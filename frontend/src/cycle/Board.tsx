import type { ReactNode } from 'react';
import type { TaskNode } from '../api.ts';
import { type Column, type Status, columnOf, columns } from '../model/status.ts';
import { Skeleton } from '../ui/Skeleton.tsx';
import { RepositoryTags, StatusLabel } from '../ui/Status.tsx';

/** A task as the board and the list show it: its node, and how it stands. */
export type Row = { readonly node: TaskNode; readonly status: Status };

/** The rows of [column]: the person's reviews first, then the rest that need them. */
export function rowsOf(rows: readonly Row[], column: Column): readonly Row[] {
  const rank = ({ node, status }: Row) =>
    (node.stage === 'human_review' ? 0 : 2) + (status.ask === undefined ? 1 : 0);
  return rows
    .filter((row) => columnOf(row.node.stage) === column)
    .sort((a, b) => rank(a) - rank(b));
}

/** The titles of the tasks [node] depends on. */
export const dependenciesOf = (node: TaskNode, titles: ReadonlyMap<string, string>) =>
  node.dependsOn.flatMap((id) => titles.get(id) ?? []).join(', ');

/**
 * A cycle's tasks as columns, in the order a task moves through them, aligned as a table: each
 * card says how its task stands, what it's doing now, and where it works.
 */
export function Board({
  rows,
  loading,
  titles,
  selected,
  onSelect,
  newTask,
}: {
  readonly rows: readonly Row[];
  /** How many placeholder cards to show while the tasks are read, or 0. */
  readonly loading: number;
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
  /** The button that writes a new task, at the head of the first column. */
  readonly newTask: ReactNode;
}) {
  return (
    <div className="board">
      {columns.map((column) => {
        const cards = rowsOf(rows, column.id);
        return (
          <section key={column.id} className="board-column">
            <header className="board-column-head">
              <span>{column.label}</span>
              <span className="count">{loading > 0 ? '·' : cards.length}</span>
              {column.id === 'planned' && (
                <>
                  <span className="spacer" />
                  {newTask}
                </>
              )}
            </header>
            <div className="board-column-hint">{column.hint}</div>
            <div className="board-cards">
              {cards.map(({ node, status }) => (
                <button
                  key={node.id}
                  className={`board-card${selected === node.id ? ' selected' : ''}`}
                  onClick={() => onSelect(node.id)}
                >
                  <span className="board-card-title">{node.title}</span>
                  <StatusLabel status={status} />
                  {node.activity !== null && (
                    <span className="board-card-line live-line">{node.activity}</span>
                  )}
                  {node.stage === 'waiting' && (
                    <span className="board-card-line">after {dependenciesOf(node, titles)}</span>
                  )}
                  <RepositoryTags names={node.repositories} />
                </button>
              ))}
              {loading > 0 &&
                Array.from(
                  { length: column.id === 'planned' ? loading : Math.ceil(loading / 3) },
                  (_, index) => (
                    <div key={index} className="board-card waiting" aria-hidden>
                      <Skeleton width="75%" height={14} />
                      <Skeleton width="45%" />
                      <Skeleton width={70} height={16} />
                    </div>
                  ),
                )}
              {loading === 0 && cards.length === 0 && (
                <div className="board-column-empty">Nothing here</div>
              )}
            </div>
          </section>
        );
      })}
    </div>
  );
}
