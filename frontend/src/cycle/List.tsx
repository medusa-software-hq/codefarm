import type { ReactNode } from 'react';
import { columns } from '../model/status.ts';
import { Skeleton } from '../ui/Skeleton.tsx';
import { RepositoryTags, StatusLabel } from '../ui/Status.tsx';
import { type Row, dependenciesOf, rowsOf } from './Board.tsx';

/** A cycle's tasks as a dense table, grouped as the board's columns are. */
export function List({
  rows,
  loading,
  titles,
  selected,
  onSelect,
  newTask,
}: {
  readonly rows: readonly Row[];
  /** How many placeholder rows to show while the tasks are read, or 0. */
  readonly loading: number;
  readonly titles: ReadonlyMap<string, string>;
  readonly selected: string | null;
  readonly onSelect: (id: string) => void;
  /** The button that writes a new task, in the first group's heading. */
  readonly newTask: ReactNode;
}) {
  return (
    <div className="list">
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
          const group = rowsOf(rows, column.id);
          if (group.length === 0 && column.id !== 'planned' && loading === 0) {
            return null;
          }
          return (
            <tbody key={column.id}>
              <tr className="list-group">
                <td colSpan={5}>
                  <div className="list-group-head">
                    {column.label} <span className="count">{loading > 0 ? '·' : group.length}</span>
                    {column.id === 'planned' && (
                      <>
                        <span className="spacer" />
                        {newTask}
                      </>
                    )}
                  </div>
                </td>
              </tr>
              {loading > 0 &&
                Array.from({ length: column.id === 'planned' ? loading : 1 }, (_, index) => (
                  <tr key={`waiting-${index}`} className="list-waiting" aria-hidden>
                    <td>
                      <Skeleton width="70%" />
                    </td>
                    <td>
                      <Skeleton width={110} />
                    </td>
                    <td>
                      <Skeleton width={70} />
                    </td>
                    <td>
                      <Skeleton width={90} />
                    </td>
                    <td />
                  </tr>
                ))}
              {group.map(({ node, status }) => (
                <tr
                  key={node.id}
                  className={`list-row${selected === node.id ? ' selected' : ''}`}
                  onClick={() => onSelect(node.id)}
                >
                  <td className="list-title">{node.title}</td>
                  <td>
                    <StatusLabel status={status} />
                  </td>
                  <td>
                    <RepositoryTags names={node.repositories} />
                  </td>
                  <td className="muted">{dependenciesOf(node, titles) || '—'}</td>
                  <td className="muted live-line list-now">{node.activity ?? ''}</td>
                </tr>
              ))}
            </tbody>
          );
        })}
      </table>
    </div>
  );
}
