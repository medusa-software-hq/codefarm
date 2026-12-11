import './TaskPanel.css';
import { useCallback, useState } from 'react';
import { type Cycle, type ListedRepository, type Task, getTask } from '../api.ts';
import { usePolling } from '../app/data.ts';
import { lockReason, statusOf } from '../model/status.ts';
import { Skeleton, SkeletonLines } from '../ui/Skeleton.tsx';
import { StatusLabel } from '../ui/Status.tsx';
import { Composer } from './Composer.tsx';
import { Definition } from './Definition.tsx';
import { RunLog } from './RunLog.tsx';
import { TaskDialog } from './TaskDialog.tsx';

/** How often an open task is read again, to follow its job, in milliseconds. */
const taskPollMs = 1000;

type Tab = 'definition' | 'run';

/**
 * A task beside its cycle: how it stands, its pull requests once published, and two tabs: its
 * definition, and its run, with what the person can do about it.
 */
export function TaskPanel({
  id,
  cycle,
  repositories,
  onOpen,
  onClose,
  onError,
  act,
}: {
  readonly id: string;
  /** The task's cycle, or null while it's first read. */
  readonly cycle: Cycle | null;
  readonly repositories: readonly ListedRepository[];
  readonly onOpen: (id: string | null) => void;
  readonly onClose: () => void;
  readonly onError: (error: unknown) => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [task, setTask] = useState<Task | null>(null);
  const [tab, setTab] = useState<Tab | null>(null);
  const [editing, setEditing] = useState(false);

  const reload = useCallback(async () => {
    try {
      setTask(await getTask(id));
    } catch (error) {
      onError(error);
    }
  }, [id, onError]);
  usePolling(
    useCallback(() => void reload(), [reload]),
    taskPollMs,
  );

  // Reads the task again after each action, so what it did shows at once
  const actHere = (action: () => Promise<unknown>) =>
    act(async () => {
      await action();
      await reload();
    });

  const node = cycle?.tasks.find((candidate) => candidate.id === id);
  const status =
    task !== null && cycle !== null
      ? statusOf(task.stage, task.jobs.at(-1)?.state, cycle.state)
      : node !== undefined && cycle !== null
        ? statusOf(node.stage, node.state, cycle.state)
        : null;
  const title = task?.title ?? node?.title;
  const shown: Tab = tab ?? (task !== null && task.jobs.length === 0 ? 'definition' : 'run');
  const published = task?.repositories.filter(({ pullRequestUrl }) => pullRequestUrl) ?? [];

  return (
    <aside className="panel" aria-busy={task === null}>
      <header className="panel-header">
        <div className="panel-heading">
          {status !== null ? <StatusLabel status={status} /> : <Skeleton width={110} />}
          {title !== undefined ? <h2>{title}</h2> : <Skeleton width="70%" height={22} />}
          {published.length > 0 && (
            <div className="panel-pull-requests">
              {published.map((repository) => (
                <a
                  key={repository.name}
                  className="panel-pull-request"
                  href={repository.pullRequestUrl!}
                  target="_blank"
                  rel="noreferrer"
                >
                  {repository.name} ↗
                </a>
              ))}
            </div>
          )}
        </div>
        <button className="bare close" onClick={onClose} aria-label="Close" title="Close (Esc)">
          ×
        </button>
      </header>

      <div className="panel-tabs" role="tablist">
        {(['definition', 'run'] as const).map((value) => (
          <button
            key={value}
            role="tab"
            aria-selected={shown === value}
            className={shown === value ? 'active' : ''}
            disabled={task === null}
            onClick={() => setTab(value)}
          >
            {value === 'definition' ? 'Definition' : 'Run'}
          </button>
        ))}
      </div>

      {task === null || cycle === null ? (
        <div className="panel-body waiting">
          <Skeleton height={44} />
          <SkeletonLines lines={4} />
          <SkeletonLines lines={3} />
        </div>
      ) : shown === 'definition' ? (
        <Definition task={task} cycle={cycle} onEdit={() => setEditing(true)} onOpen={onOpen} />
      ) : (
        <div className="panel-body">
          {task.jobs.length === 0 ? (
            <div className="empty small">
              {task.stage === 'waiting'
                ? `Starts once ${task.dependsOn
                    .filter((link) => link.stage !== 'published')
                    .map((link) => `“${link.title}”`)
                    .join(' and ')} ${task.dependsOn.length === 1 ? 'is' : 'are'} published.`
                : 'Not started. Its agent starts once the cycle runs and the tasks it depends on are published.'}
            </div>
          ) : (
            <RunLog
              task={task}
              activity={node?.activity ?? null}
              blocked={lockReason(cycle)}
              act={actHere}
            />
          )}
          {(status?.ask === 'review' || status?.ask === 'idle') && (
            <Composer task={task} blocked={lockReason(cycle)} act={actHere} />
          )}
        </div>
      )}

      {editing && task !== null && cycle !== null && (
        <TaskDialog
          cycle={cycle}
          task={task}
          repositories={repositories}
          onClose={() => setEditing(false)}
          onSaved={() => {
            setEditing(false);
            void reload();
          }}
          onDeleted={() => {
            setEditing(false);
            onClose();
          }}
          act={act}
        />
      )}
    </aside>
  );
}
