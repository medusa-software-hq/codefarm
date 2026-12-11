import { useState } from 'react';
import { type Cycle, type Task, approve, retry, sendFeedback } from '../api.ts';
import { liveLine, useTasks } from './CycleView.tsx';
import { type Ask, lastWords, shortName, taskStatus, verdictOf } from './model.ts';

const groups: readonly { readonly ask: Ask; readonly label: string }[] = [
  { ask: 'question', label: 'Agents waiting for an answer' },
  { ask: 'review', label: 'Ready for your review' },
  { ask: 'failed', label: 'Failed' },
  { ask: 'stopped', label: 'Stopped' },
];

/**
 * What needs the person, across the current cycle, each with the action it needs inline: answer the
 * agent, approve the work, or try again. Below, what's moving, so they know it's not stuck.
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
  if (current === null) {
    return <div className="v2-empty">Loading…</div>;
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
  onOpen,
  onChanged,
  onError,
}: {
  readonly task: Task;
  readonly ask: Ask;
  readonly onOpen: () => void;
  readonly onChanged: () => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const [reply, setReply] = useState('');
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

      {ask === 'question' && <blockquote>{lastWords(job)}</blockquote>}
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

      {ask === 'question' ? (
        <div className="v2-inbox-reply">
          <input
            placeholder="Answer…"
            value={reply}
            onChange={(event) => setReply(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter' && reply.trim()) {
                void act(() => sendFeedback(task.id, reply));
              }
            }}
          />
          <button
            className="primary"
            disabled={!reply.trim()}
            onClick={() => void act(() => sendFeedback(task.id, reply))}
          >
            Reply
          </button>
        </div>
      ) : (
        <div className="v2-next-actions">
          {ask === 'review' && (
            <button className="primary" onClick={() => void act(() => approve(task.id))}>
              ✓ Approve and publish
            </button>
          )}
          {(ask === 'failed' || ask === 'stopped') && (
            <button className="primary" onClick={() => void act(() => retry(task.id))}>
              ↻ Try again
            </button>
          )}
          <button onClick={onOpen}>Open</button>
        </div>
      )}
    </article>
  );
}
