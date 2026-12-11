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
  deleteTask,
  editTask,
  getTask,
  retry,
  sendFeedback,
  setDependencies,
} from '../api.ts';
import { liveLine } from './CycleView.tsx';
import {
  lastWords,
  pipelineOf,
  shortName,
  stageIndex,
  statusOf,
  taskStatus,
  verdictOf,
} from './model.ts';
import { TaskFields, type Fields } from './NewTask.tsx';

/**
 * A task beside its cycle, led by what to do with it now: review and approve its work, answer its
 * agent, retry it, or edit it while it's a draft. Below come its pull requests, its neighbours in
 * the graph, and what its jobs did, the latest open.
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
  const draft = task.stage === 'draft' && (cycle.state === 'editing' || cycle.state === 'draft');

  return (
    <aside className="v2-panel">
      <header className="v2-panel-header">
        <div>
          <div className={`v2-card-status ${status.tone}`}>
            <span className={`v2-dot ${status.tone}`} />
            {status.label}
          </div>
          <h2>{task.title}</h2>
          <code className="v2-branch">{task.branch}</code>
        </div>
        <button className="v2-icon-button" onClick={onClose} title="Close (Esc)">
          ×
        </button>
      </header>

      {task.stage !== 'draft' && <Pipeline task={task} />}

      {draft ? (
        <DraftEditor
          key={task.id}
          task={task}
          cycle={cycle}
          repositories={repositories}
          onSave={(fields) =>
            act(async () => {
              await editTask(task.id, fields);
              await setDependencies(task.id, fields.dependsOn);
            })
          }
          onDelete={() =>
            act(async () => {
              await deleteTask(task.id);
              onClose();
            })
          }
        />
      ) : (
        <>
          <NextStep task={task} cycle={cycle} act={act} />

          <section className="v2-section">
            <h3>What to do</h3>
            <p className="v2-description">{task.description}</p>
          </section>

          <section className="v2-section">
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
                      {repository.title}{' '}
                      <span className="v2-muted">· submitted, not published</span>
                    </span>
                  ) : (
                    <span className="v2-muted">nothing submitted yet</span>
                  )}
                </li>
              ))}
            </ul>
          </section>
        </>
      )}

      {(task.dependsOn.length > 0 || task.dependents.length > 0) && (
        <section className="v2-section">
          <h3>Dependencies</h3>
          {task.dependsOn.length > 0 && (
            <div className="v2-links">
              <span className="v2-muted">Builds on</span>
              {task.dependsOn.map((link) => (
                <button key={link.id} className="v2-link" onClick={() => onOpen(link.id)}>
                  <span className={`v2-dot ${statusOf(link.stage, null, cycle.state).tone}`} />
                  {link.title}
                </button>
              ))}
            </div>
          )}
          {task.dependents.length > 0 && (
            <div className="v2-links">
              <span className="v2-muted">Unblocks</span>
              {task.dependents.map((link) => (
                <button key={link.id} className="v2-link" onClick={() => onOpen(link.id)}>
                  <span className={`v2-dot ${statusOf(link.stage, null, cycle.state).tone}`} />
                  {link.title}
                </button>
              ))}
            </div>
          )}
        </section>
      )}

      {task.jobs.length > 0 && (
        <section className="v2-section">
          <h3>Activity</h3>
          {[...task.jobs].reverse().map((job, index) => (
            <JobView key={task.jobs.length - index} job={job} open={index === 0} />
          ))}
        </section>
      )}
    </aside>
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

function DraftEditor({
  task,
  cycle,
  repositories,
  onSave,
  onDelete,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly repositories: readonly ListedRepository[];
  readonly onSave: (fields: Fields) => Promise<void>;
  readonly onDelete: () => void;
}) {
  const initial: Fields = {
    title: task.title,
    description: task.description,
    repositories: task.repositories.map(({ name }) => name),
    aiReview: task.aiReview,
    humanReview: task.humanReview,
    dependsOn: task.dependsOn.map(({ id }) => id),
  };
  const [fields, setFields] = useState(initial);
  const dirty = JSON.stringify(fields) !== JSON.stringify(initial);
  return (
    <div className="v2-section">
      <TaskFields
        fields={fields}
        onChange={setFields}
        repositories={repositories}
        cycle={cycle}
        self={task.id}
      />
      <div className="v2-next-actions">
        <button className="primary" disabled={!dirty} onClick={() => void onSave(fields)}>
          Save
        </button>
        {dirty && <button onClick={() => setFields(initial)}>Discard changes</button>}
        <span className="v2-spacer" />
        <button className="danger" onClick={onDelete}>
          Delete
        </button>
      </div>
    </div>
  );
}

const jobLabels = { work: 'Agent run', review: 'AI review', publish: 'Publishing' } as const;

/** One job: a one-line summary, unfolding into what the agent said and the tools it ran. */
function JobView({ job, open }: { readonly job: Job; readonly open: boolean }) {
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
          ? 'approved'
          : 'asked for changes'
        : 'done'
      : job.state;
  return (
    <details className={`v2-job ${job.state}`} open={open}>
      <summary>
        <span className="v2-job-kind">{jobLabels[job.kind]}</span>
        <span className="v2-muted">
          {calls.length > 0 && `${calls.length} tool call${calls.length === 1 ? '' : 's'} · `}
          {outcome}
        </span>
      </summary>
      <div className="v2-job-body">
        {job.messages.map((message, index) => (
          <MessageView key={index} message={message} results={results} />
        ))}
        {job.partial && <p className="v2-said streaming">{job.partial}</p>}
        {job.step && <p className="v2-step">{job.step}…</p>}
        {job.error && <p className="v2-error">{job.error}</p>}
      </div>
    </details>
  );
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
    return <div className="v2-prompt">{message.content}</div>;
  }
  return (
    <>
      {message.content && <p className="v2-said">{message.content}</p>}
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
