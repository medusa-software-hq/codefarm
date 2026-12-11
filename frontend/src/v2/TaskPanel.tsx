import { useEffect, useState } from 'react';
import {
  type Cycle,
  type Job,
  type ListedRepository,
  type Message,
  type Task,
  type ToolCall,
  approve,
  cancel,
  getTask,
  retry,
  sendFeedback,
} from '../api.ts';
import { liveLine } from './CycleView.tsx';
import { Markdown } from './Markdown.tsx';
import {
  lastWords,
  pipelineOf,
  shortName,
  stageIndex,
  statusOf,
  taskStatus,
  verdictOf,
} from './model.ts';
import { TaskDialog } from './NewTask.tsx';

type Tab = 'definition' | 'run';

/**
 * A task beside its cycle. What needs the person comes first, above everything: approving its
 * work, answering its agent, or trying again. Then two tabs: its definition, read-only and frozen
 * once it has started, edited in the task dialog while it's a draft; and its run, with its pull
 * requests and a tab for each of its jobs.
 */
export function TaskPanel({
  id,
  cycle,
  repositories,
  onOpen,
  onClose,
  onChanged,
  onError,
}: {
  readonly id: string;
  readonly cycle: Cycle | null;
  readonly repositories: readonly ListedRepository[];
  readonly onOpen: (id: string) => void;
  readonly onClose: () => void;
  readonly onChanged: () => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const [task, setTask] = useState<Task | null>(null);
  const [tab, setTab] = useState<Tab | null>(null);
  const [editing, setEditing] = useState(false);

  const reload = async () => {
    try {
      setTask(await getTask(id));
    } catch (error) {
      onError(error);
    }
  };

  useEffect(() => {
    void reload();
    const timer = setInterval(() => void reload(), 1000);
    return () => clearInterval(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id]);

  const act = async (action: () => Promise<unknown>) => {
    try {
      await action();
      await reload();
      await onChanged();
    } catch (error) {
      onError(error);
    }
  };

  if (task === null || cycle === null) {
    return <aside className="v2-panel">Loading…</aside>;
  }

  const status = taskStatus(task, cycle.state);
  const editable = task.stage === 'draft' && (cycle.state === 'editing' || cycle.state === 'draft');
  // A task that has run opens on its run, one that hasn't on its definition
  const shown: Tab = tab ?? (task.jobs.length > 0 ? 'run' : 'definition');

  return (
    <aside className="v2-panel">
      <header className="v2-panel-header">
        <div>
          <div className={`v2-card-status ${status.tone}`}>
            <span className={`v2-dot ${status.tone}`} />
            {status.label}
          </div>
          <h2>{task.title}</h2>
        </div>
        <button className="v2-icon-button" onClick={onClose} title="Close (Esc)">
          ×
        </button>
      </header>

      {task.stage !== 'draft' && <Pipeline task={task} />}

      {status.ask !== undefined && <NextStep task={task} cycle={cycle} act={act} />}

      <div className="v2-tabs" role="tablist">
        <button
          role="tab"
          className={shown === 'definition' ? 'active' : ''}
          onClick={() => setTab('definition')}
        >
          Definition
          {!editable && (
            <span className="v2-lock" title="Frozen">
              🔒
            </span>
          )}
        </button>
        <button
          role="tab"
          className={shown === 'run' ? 'active' : ''}
          onClick={() => setTab('run')}
        >
          Run
          {task.jobs.length > 0 && <span className="v2-count">{task.jobs.length}</span>}
        </button>
      </div>

      {shown === 'definition' ? (
        <Definition
          task={task}
          cycle={cycle}
          editable={editable}
          onEdit={() => setEditing(true)}
          onOpen={onOpen}
        />
      ) : (
        <Run task={task} cycle={cycle} act={act} showNext={status.ask === undefined} />
      )}

      {editing && (
        <TaskDialog
          cycle={cycle}
          task={task}
          repositories={repositories}
          onClose={() => setEditing(false)}
          onSaved={async () => {
            setEditing(false);
            await reload();
            await onChanged();
          }}
          onDeleted={async () => {
            setEditing(false);
            await onChanged();
            onClose();
          }}
          onError={onError}
        />
      )}
    </aside>
  );
}

/** Why a task's definition can't change now. */
function frozenReason(task: Task, cycle: Cycle): string {
  if (cycle.state === 'past') {
    return 'This cycle is over.';
  }
  if (task.stage === 'draft') {
    return 'Stop the cycle to edit tasks that haven\u2019t started.';
  }
  if (task.stage === 'waiting') {
    return 'Frozen while the cycle runs. Stop the cycle to change it before it starts.';
  }
  return 'Frozen: the agent started from this definition. To change course, give it feedback.';
}

const reviewsText = (task: Task) =>
  task.aiReview && task.humanReview
    ? 'An AI, then you'
    : task.aiReview
      ? 'An AI only'
      : task.humanReview
        ? 'You only'
        : 'None: published as soon as it\u2019s submitted';

/** The task's definition, read-only, in full: what to do, where, after what, and the reviews. */
function Definition({
  task,
  cycle,
  editable,
  onEdit,
  onOpen,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly editable: boolean;
  readonly onEdit: () => void;
  readonly onOpen: (id: string) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const long = task.description.length > 900;
  return (
    <div className="v2-tab-body">
      <div className={`v2-definition-bar${editable ? '' : ' frozen'}`}>
        {editable ? (
          <>
            <span className="v2-muted">A draft: it can change until the cycle runs.</span>
            <button className="primary" onClick={onEdit}>
              Edit
            </button>
          </>
        ) : (
          <span>🔒 {frozenReason(task, cycle)}</span>
        )}
      </div>

      <dl className="v2-props">
        <dt>Repositories</dt>
        <dd>
          <span className="v2-repos">
            {task.repositories.map(({ name }) => (
              <span key={name} className="v2-repo" title={name}>
                {name}
              </span>
            ))}
          </span>
        </dd>
        <dt>Starts after</dt>
        <dd>
          {task.dependsOn.length === 0 ? (
            <span className="v2-muted">Nothing: starts when the cycle runs</span>
          ) : (
            <span className="v2-links">
              {task.dependsOn.map((link) => (
                <button key={link.id} className="v2-link" onClick={() => onOpen(link.id)}>
                  <span className={`v2-dot ${statusOf(link.stage, null, cycle.state).tone}`} />
                  {link.title}
                </button>
              ))}
            </span>
          )}
        </dd>
        {task.dependents.length > 0 && (
          <>
            <dt>Unblocks</dt>
            <dd>
              <span className="v2-links">
                {task.dependents.map((link) => (
                  <button key={link.id} className="v2-link" onClick={() => onOpen(link.id)}>
                    <span className={`v2-dot ${statusOf(link.stage, null, cycle.state).tone}`} />
                    {link.title}
                  </button>
                ))}
              </span>
            </dd>
          </>
        )}
        <dt>Reviewed by</dt>
        <dd>{reviewsText(task)}</dd>
        <dt>Branch</dt>
        <dd>
          <code>{task.branch}</code>
        </dd>
      </dl>

      <div className={`v2-description-box${long && !expanded ? ' clipped' : ''}`}>
        <Markdown text={task.description} />
        {long && !expanded && (
          <button className="v2-show-more" onClick={() => setExpanded(true)}>
            Show all
          </button>
        )}
      </div>
    </div>
  );
}

const jobLabels = { work: 'Agent', review: 'AI review', publish: 'Publish' } as const;

const jobMark = (job: Job) =>
  job.state === 'running' || job.state === 'queued'
    ? 'running'
    : job.state === 'failed'
      ? 'failed'
      : job.state === 'cancelled'
        ? 'attention'
        : job.kind === 'review' && job.approved === false
          ? 'attention'
          : 'done';

/** The task's run: where it stands, its pull requests, and a tab for each of its jobs. */
function Run({
  task,
  cycle,
  act,
  showNext,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
  readonly showNext: boolean;
}) {
  const [picked, setPicked] = useState<number | null>(null);
  if (task.jobs.length === 0) {
    return (
      <div className="v2-tab-body">
        {showNext && <NextStep task={task} cycle={cycle} act={act} />}
        <div className="v2-empty small">
          {task.stage === 'draft'
            ? 'Not started. Its agent starts once the cycle runs and the tasks it depends on are published.'
            : 'Nothing has run yet.'}
        </div>
      </div>
    );
  }
  const last = task.jobs.length - 1;
  const index = picked !== null && picked <= last ? picked : last;
  const job = task.jobs[index]!;
  // Numbers each kind of job, so a second agent run reads as such
  const counts = new Map<string, number>();
  const names = task.jobs.map((candidate) => {
    const count = (counts.get(candidate.kind) ?? 0) + 1;
    counts.set(candidate.kind, count);
    return count > 1 ? `${jobLabels[candidate.kind]} ${count}` : jobLabels[candidate.kind];
  });

  return (
    <div className="v2-tab-body">
      {showNext && <NextStep task={task} cycle={cycle} act={act} />}

      <section className="v2-run-section">
        <h3>Pull requests</h3>
        <ul className="v2-prs">
          {task.repositories.map((repository) => (
            <li key={repository.name}>
              <span className="v2-repo">{shortName(repository.name)}</span>
              {repository.pullRequestUrl ? (
                <a href={repository.pullRequestUrl} target="_blank" rel="noreferrer">
                  {repository.title ?? 'Pull request'} ↗
                </a>
              ) : repository.title ? (
                <span>
                  {repository.title} <span className="v2-muted">· submitted, not published</span>
                </span>
              ) : (
                <span className="v2-muted">nothing submitted yet</span>
              )}
            </li>
          ))}
        </ul>
      </section>

      <section className="v2-run-section">
        <h3>Timeline</h3>
        <div className="v2-subtabs" role="tablist">
          {task.jobs.map((candidate, position) => (
            <button
              key={position}
              role="tab"
              className={position === index ? 'active' : ''}
              onClick={() => setPicked(position === last ? null : position)}
            >
              <span className={`v2-dot ${jobMark(candidate)}`} />
              {names[position]}
            </button>
          ))}
        </div>
        <JobView job={job} />
      </section>
    </div>
  );
}

/** One job: how it went, what started it, what the agent said, and the tools it ran. */
function JobView({ job }: { readonly job: Job }) {
  const calls = job.messages.flatMap((message) => message.tool_calls ?? []);
  const results = new Map(
    job.messages
      .filter((message) => message.role === 'tool')
      .map((message) => [message.tool_call_id, message.content]),
  );
  const outcome =
    job.state === 'done'
      ? job.kind === 'review'
        ? job.approved
          ? 'Approved'
          : 'Asked for changes'
        : 'Done'
      : job.state === 'running'
        ? 'Running'
        : job.state[0]!.toUpperCase() + job.state.slice(1);
  return (
    <div className="v2-job">
      <div className="v2-job-summary">
        <span className={`v2-card-status ${jobMark(job)}`}>
          <span className={`v2-dot ${jobMark(job)}`} />
          {outcome}
        </span>
        <span className="v2-muted">
          {calls.length} tool call{calls.length === 1 ? '' : 's'}
        </span>
      </div>
      <div className="v2-job-body">
        {job.messages.map((message, index) => (
          <MessageView key={index} message={message} results={results} />
        ))}
        {job.partial && <p className="v2-said streaming">{job.partial}</p>}
        {job.step && <p className="v2-step">{job.step}…</p>}
        {job.error && <p className="v2-error">{job.error}</p>}
        {job.messages.length === 0 && !job.step && !job.partial && (
          <p className="v2-muted">
            {job.kind === 'publish'
              ? 'Opens or updates a pull request in each repository.'
              : 'Nothing yet.'}
          </p>
        )}
      </div>
    </div>
  );
}

/** The steps of the task's way to a pull request, and where it is on it. */
function Pipeline({ task }: { readonly task: Task }) {
  const steps = pipelineOf(task);
  const at = stageIndex(task.stage);
  const job = task.jobs.at(-1);
  return (
    <ol className="v2-pipeline">
      {steps.map((step) => {
        const index = stageIndex(step.stage);
        const state =
          task.stage === 'published' || at > index
            ? 'done'
            : at === index
              ? job?.state === 'failed'
                ? 'failed'
                : 'now'
              : 'later';
        return (
          <li key={step.stage} className={state}>
            <span className="v2-pipeline-mark" />
            {step.label}
          </li>
        );
      })}
    </ol>
  );
}

/** The one thing the person can do with the task now, up front. */
function NextStep({
  task,
  cycle,
  act,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [reply, setReply] = useState('');
  const [changing, setChanging] = useState(false);
  const status = taskStatus(task, cycle.state);
  const job = task.jobs.at(-1);
  const send = () =>
    void act(async () => {
      await sendFeedback(task.id, reply);
      setReply('');
      setChanging(false);
    });

  const replyBox = (placeholder: string, label: string) => (
    <div className="v2-reply">
      <textarea
        autoFocus
        rows={3}
        placeholder={placeholder}
        value={reply}
        onChange={(event) => setReply(event.target.value)}
        onKeyDown={(event) => {
          if (event.key === 'Enter' && (event.metaKey || event.ctrlKey) && reply.trim()) {
            send();
          }
        }}
      />
      <div className="v2-reply-actions">
        <span className="v2-muted">⌘↵ to send</span>
        <button className="primary" disabled={!reply.trim()} onClick={send}>
          {label}
        </button>
      </div>
    </div>
  );

  if (status.ask === 'review') {
    const aiReview = [...task.jobs].reverse().find((candidate) => candidate.kind === 'review');
    const verdict = aiReview === undefined ? null : verdictOf(aiReview);
    return (
      <div className="v2-next attention">
        <div className="v2-next-title">Ready for your review</div>
        <p>
          The agent submitted to {task.repositories.length} repositor
          {task.repositories.length === 1 ? 'y' : 'ies'}. Approving opens the pull requests.
        </p>
        {verdict !== null && (
          <blockquote>
            <strong>AI review approved:</strong> {verdict}
          </blockquote>
        )}
        {changing ? (
          replyBox('What should change?', 'Send back to the agent')
        ) : (
          <div className="v2-next-actions">
            <button className="primary" onClick={() => void act(() => approve(task.id))}>
              ✓ Approve and publish
            </button>
            <button onClick={() => setChanging(true)}>Request changes</button>
          </div>
        )}
      </div>
    );
  }

  if (status.ask === 'question') {
    return (
      <div className="v2-next attention">
        <div className="v2-next-title">The agent is waiting for you</div>
        <blockquote>{lastWords(job)}</blockquote>
        {replyBox('Answer the agent…', 'Reply and continue')}
      </div>
    );
  }

  if (status.ask === 'failed' || status.ask === 'stopped') {
    return (
      <div className="v2-next failed">
        <div className="v2-next-title">
          {status.ask === 'failed'
            ? `${job?.kind === 'work' ? 'The agent' : 'The job'} failed`
            : 'Stopped'}
        </div>
        {job?.error && <p className="v2-error">{job.error}</p>}
        {changing ? (
          replyBox('Tell the agent what to do differently…', 'Send and run again')
        ) : (
          <div className="v2-next-actions">
            <button className="primary" onClick={() => void act(() => retry(task.id))}>
              ↻ Try again
            </button>
            <button onClick={() => setChanging(true)}>Try again with a note</button>
          </div>
        )}
      </div>
    );
  }

  if (status.lane === 'moving') {
    return (
      <div className="v2-next running">
        <div className="v2-next-title">{status.label}</div>
        <p className="v2-live">{liveLine(task)}</p>
        <div className="v2-next-actions">
          <button onClick={() => void act(() => cancel(task.id))}>■ Stop</button>
        </div>
      </div>
    );
  }

  if (status.lane === 'blocked') {
    return (
      <div className="v2-next">
        <div className="v2-next-title">Starts once these are published</div>
        <p>
          {task.dependsOn
            .filter((link) => link.stage !== 'published')
            .map((link) => link.title)
            .join(', ')}
        </p>
      </div>
    );
  }

  if (task.stage === 'published') {
    return (
      <div className="v2-next done">
        <div className="v2-next-title">Published</div>
        <p>Pull requests are open; merge them on GitHub.</p>
      </div>
    );
  }

  return null;
}

function MessageView({
  message,
  results,
}: {
  readonly message: Message;
  readonly results: ReadonlyMap<string | undefined, string | undefined>;
}) {
  if (message.role === 'tool') {
    return null;
  }
  if (message.role === 'user') {
    return <Markdown className="v2-prompt" text={message.content ?? ''} />;
  }
  return (
    <>
      {message.content && <Markdown className="v2-said" text={message.content} />}
      {message.tool_calls?.map((call) => (
        <ToolView key={call.id} call={call} result={results.get(call.id)} />
      ))}
    </>
  );
}

function ToolView({
  call,
  result,
}: {
  readonly call: ToolCall;
  readonly result: string | undefined;
}) {
  let summary = call.function.arguments;
  try {
    const args = JSON.parse(call.function.arguments) as Record<string, string>;
    summary = args['command'] ?? args['path'] ?? args['repository'] ?? args['summary'] ?? '';
  } catch {
    // As it came
  }
  return (
    <details className="v2-tool">
      <summary>
        <code className="v2-tool-name">{call.function.name}</code>
        <code className="v2-tool-arg">{summary}</code>
        {result === undefined && <span className="v2-spinner" />}
      </summary>
      {result !== undefined && <pre>{result}</pre>}
    </details>
  );
}
