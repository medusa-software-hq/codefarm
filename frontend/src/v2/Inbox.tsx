import { type Cycle, type Task, approve, retry } from '../api.ts';
import { liveLine, useTasks } from './CycleView.tsx';
import { type Ask, lastWords, shortName, taskStatus, verdictOf } from './model.ts';
import { Skeleton, SkeletonLines } from './Skeleton.tsx';
import { Tip } from './Tip.tsx';

const groups: readonly { readonly ask: Ask; readonly label: string }[] = [
  { ask: 'review', label: 'Ready for your review' },
  { ask: 'failed', label: 'Failed' },
  { ask: 'stopped', label: 'Stopped' },
];

/**
 * What needs the person, across the current cycle, each with the action it needs inline: approve the
 * work, or try again. Below, what's moving, so they know it's not stuck.
 */
export function Inbox({
  current,
  onOpen,
  onChanged,
  onError,
}: {
  readonly current: Cycle | null;
  readonly onOpen: (taskId: string) => void;
  readonly onChanged: () => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const tasks = useTasks(current);
  if (current === null || tasks === null) {
    return (
      <div className="v2-inbox" aria-busy>
        <header className="v2-cycle-header">
          <div className="v2-cycle-title">
            <h1>Inbox</h1>
            {current !== null && <span className="v2-muted">Cycle {current.number}</span>}
          </div>
        </header>
        <section className="v2-inbox-group">
          <h3>
            <Skeleton width={160} height={14} />
          </h3>
          {[0, 1].map((index) => (
            <article key={index} className="v2-inbox-item v2-inbox-wait">
              <Skeleton width="45%" height={15} />
              <SkeletonLines lines={2} />
              <Skeleton width={150} height={28} />
            </article>
          ))}
        </section>
      </div>
    );
  }

  const all = current.tasks.flatMap((node) => {
    const task = tasks.get(node.id);
    return task === undefined ? [] : [{ task, status: taskStatus(task, current.state) }];
  });
  const asks = all.filter(({ status }) => status.ask !== undefined);
  const moving = all.filter(({ status }) => status.lane === 'moving');

  return (
    <div className="v2-inbox">
      <header className="v2-cycle-header">
        <div className="v2-cycle-title">
          <h1>Inbox</h1>
          <span className="v2-muted">Cycle {current.number}</span>
        </div>
      </header>

      {asks.length === 0 ? (
        <div className="v2-inbox-zero">
          <div className="v2-inbox-zero-mark">✓</div>
          Nothing needs you.
          {moving.length > 0 &&
            ` ${moving.length} task${moving.length === 1 ? ' is' : 's are'} moving on their own.`}
        </div>
      ) : (
        groups.map(({ ask, label }) => {
          const items = asks.filter(({ status }) => status.ask === ask);
          if (items.length === 0) {
            return null;
          }
          return (
            <section key={ask} className="v2-inbox-group">
              <h3>
                {label} <span className="v2-count">{items.length}</span>
              </h3>
              {items.map(({ task }) => (
                <InboxItem
                  key={task.id}
                  task={task}
                  ask={ask}
                  locked={
                    current.state === 'running' ? null : 'The cycle is stopped. Run it to carry on.'
                  }
                  onOpen={() => onOpen(task.id)}
                  onChanged={onChanged}
                  onError={onError}
                />
              ))}
            </section>
          );
        })
      )}

      {moving.length > 0 && (
        <section className="v2-inbox-group">
          <h3>
            Moving on their own <span className="v2-count">{moving.length}</span>
          </h3>
          {moving.map(({ task, status }) => (
            <button key={task.id} className="v2-inbox-moving" onClick={() => onOpen(task.id)}>
              <span className="v2-dot running" />
              <span className="v2-inbox-moving-title">{task.title}</span>
              <span className="v2-muted">{status.label}</span>
              <span className="v2-muted v2-list-live">{liveLine(task)}</span>
            </button>
          ))}
        </section>
      )}
    </div>
  );
}

function InboxItem({
  task,
  ask,
  locked,
  onOpen,
  onChanged,
  onError,
}: {
  readonly task: Task;
  readonly ask: Ask;
  /** Why its action can't be taken now, e.g. while the cycle is stopped. */
  readonly locked: string | null;
  readonly onOpen: () => void;
  readonly onChanged: () => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const job = task.jobs.at(-1);
  const act = async (action: () => Promise<unknown>) => {
    try {
      await action();
      await onChanged();
    } catch (error) {
      onError(error);
    }
  };
  const review = [...task.jobs].reverse().find((candidate) => candidate.kind === 'review');

  return (
    <article className={`v2-inbox-item ${ask}`}>
      <div className="v2-inbox-item-head">
        <button className="v2-inbox-title" onClick={onOpen}>
          {task.title}
        </button>
        <span className="v2-repos">
          {task.repositories.map(({ name }) => (
            <span key={name} className="v2-repo">
              {shortName(name)}
            </span>
          ))}
        </span>
      </div>

      {ask === 'review' && (
        <p className="v2-muted">
          {review !== undefined && verdictOf(review) !== null
            ? `AI review: ${verdictOf(review)}`
            : lastWords([...task.jobs].reverse().find((candidate) => candidate.kind === 'work'))}
        </p>
      )}
      {(ask === 'failed' || ask === 'stopped') && job?.error && (
        <p className="v2-error">{job.error}</p>
      )}

      <div className="v2-next-actions">
        {(ask === 'review' || ask === 'failed' || ask === 'stopped') && (
          <Tip text={locked ?? ''} up disabled={locked === null}>
            <button
              className="primary"
              disabled={locked !== null}
              onClick={() => void act(() => (ask === 'review' ? approve(task.id) : retry(task.id)))}
            >
              {ask === 'review' ? '✓ Approve and publish' : '↻ Try again'}
            </button>
          </Tip>
        )}
        <button onClick={onOpen}>Open</button>
      </div>
    </article>
  );
}
