import './Inbox.css';
import { type Cycle, type Task, type TaskNode, approve, retry } from '../api.ts';
import { useTasks } from '../app/data.ts';
import { lastWords, verdictOf } from '../model/log.ts';
import { type Ask, isMoving, lockReason, statusOf } from '../model/status.ts';
import { Skeleton, SkeletonLines } from '../ui/Skeleton.tsx';
import { Dot, RepositoryTags } from '../ui/Status.tsx';
import { Action } from '../ui/Tip.tsx';

const groups: readonly { readonly ask: Ask; readonly label: string }[] = [
  { ask: 'review', label: 'Ready for your review' },
  { ask: 'failed', label: 'Failed' },
  { ask: 'stopped', label: 'Stopped' },
  { ask: 'idle', label: 'Ended without submitting' },
];

/**
 * What needs the person in the current cycle, each with the action it needs inline, e.g. approve
 * the work or try again; below, what's moving on its own, so they know it isn't stuck.
 */
export function Inbox({
  current,
  onOpen,
  act,
}: {
  /** The current cycle, or null while it's first read. */
  readonly current: Cycle | null;
  readonly onOpen: (task: string) => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const rows = (current?.tasks ?? []).map((node) => ({
    node,
    status: statusOf(node.stage, node.state, current!.state),
  }));
  const asks = rows.filter(({ status }) => status.ask !== undefined && status.ask !== 'unfinished');
  const moving = rows.filter(({ status }) => isMoving(status));
  // Only what needs the person is read in full, for what it says
  const tasks = useTasks(
    asks.map(({ node }) => node.id),
    asks.map(({ node }) => [node.stage, node.state]),
  );

  return (
    <div className="inbox">
      <header className="page-header">
        <h1>Inbox</h1>
        {current !== null && <span className="muted">Cycle {current.number}</span>}
      </header>

      {current === null || (asks.length > 0 && tasks === null) ? (
        <section className="inbox-group">
          <h3>
            <Skeleton width={160} height={14} />
          </h3>
          {[0, 1].map((index) => (
            <article key={index} className="inbox-item waiting">
              <Skeleton width="45%" height={15} />
              <SkeletonLines lines={2} />
              <Skeleton width={150} height={28} />
            </article>
          ))}
        </section>
      ) : asks.length === 0 ? (
        <div className="inbox-zero">
          <div className="inbox-zero-mark">✓</div>
          Nothing needs you.
          {moving.length > 0 &&
            ` ${moving.length} task${moving.length === 1 ? ' is' : 's are'} moving on their own.`}
        </div>
      ) : (
        groups.map(({ ask, label }) => {
          const items = asks.filter(({ status }) => status.ask === ask);
          return (
            items.length > 0 && (
              <section key={ask} className="inbox-group">
                <h3>
                  {label} <span className="count">{items.length}</span>
                </h3>
                {items.map(({ node }) => (
                  <InboxItem
                    key={node.id}
                    node={node}
                    task={tasks?.get(node.id)}
                    ask={ask}
                    blocked={lockReason(current)}
                    onOpen={() => onOpen(node.id)}
                    act={act}
                  />
                ))}
              </section>
            )
          );
        })
      )}

      {moving.length > 0 && (
        <section className="inbox-group">
          <h3>
            Moving on their own <span className="count">{moving.length}</span>
          </h3>
          {moving.map(({ node, status }) => (
            <button key={node.id} className="inbox-moving" onClick={() => onOpen(node.id)}>
              <Dot tone="running" />
              <span className="inbox-moving-title">{node.title}</span>
              <span className="muted">{status.label}</span>
              <span className="muted live-line">{node.activity}</span>
            </button>
          ))}
        </section>
      )}
    </div>
  );
}

function InboxItem({
  node,
  task,
  ask,
  blocked,
  onOpen,
  act,
}: {
  readonly node: TaskNode;
  /** The task in full, once it's read. */
  readonly task: Task | undefined;
  readonly ask: Ask;
  /** Why its action can't be taken now, e.g. while the cycle is stopped. */
  readonly blocked: string | null;
  readonly onOpen: () => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const latest = task?.jobs.at(-1);
  const review = task?.jobs.findLast((job) => job.kind === 'review');
  const verdict = review === undefined ? null : verdictOf(review);
  const said =
    ask === 'review'
      ? verdict !== null
        ? `AI review: ${verdict}`
        : lastWords(task?.jobs.findLast((job) => job.kind === 'work'))
      : ask === 'idle'
        ? lastWords(latest)
        : null;

  return (
    <article className={`inbox-item ${ask}`}>
      <div className="inbox-item-head">
        <button className="bare inbox-title" onClick={onOpen}>
          {node.title}
        </button>
        <RepositoryTags names={node.repositories} />
      </div>

      {said !== null && <p className="muted inbox-said">{said}</p>}
      {(ask === 'failed' || ask === 'stopped') && latest?.error && (
        <p className="error">{latest.error}</p>
      )}

      <div className="inbox-actions">
        {ask === 'review' && (
          <Action
            className="primary"
            blocked={blocked}
            tip="Publishes the work as pull requests."
            placement="top-start"
            onClick={() => void act(() => approve(node.id))}
          >
            ✓ Approve and publish
          </Action>
        )}
        {(ask === 'failed' || ask === 'stopped') && (
          <Action
            className="primary"
            blocked={blocked}
            tip={
              ask === 'failed' ? 'Runs the step that failed again.' : 'Carries on where it stopped.'
            }
            placement="top-start"
            onClick={() => void act(() => retry(node.id))}
          >
            {ask === 'failed' ? '↻ Try again' : '↻ Carry on'}
          </Action>
        )}
        <button onClick={onOpen}>{ask === 'idle' ? 'Open and reply' : 'Open'}</button>
      </div>
    </article>
  );
}
