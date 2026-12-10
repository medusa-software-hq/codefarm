import './App.css';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  type Job,
  type JobState,
  type Stage,
  type Task,
  type TaskLink,
  type TaskOptions,
  type TaskSummary,
  type ToolCall,
  approve,
  cancel,
  createTask,
  deleteTask,
  getTask,
  isRunning,
  listTasks,
  retry,
  sendFeedback,
} from './api.ts';

/** How often a running task is read again, to follow it. */
const followInterval = 1000;

/** How often the list is read again while any of its tasks runs. */
const listInterval = 3000;

const messageOf = (error: unknown) => (error instanceof Error ? error.message : String(error));

/** What a task is doing, while a job of its stage runs. */
const runningLabels: Record<Stage, string> = {
  waiting: 'Waiting for its dependencies',
  work: 'Working',
  ai_review: 'AI review',
  human_review: 'Your review',
  publish: 'Publishing',
  published: 'Published',
};

/** What a task waits for, once its stage's job is done, or as it waits for the person. */
const idleLabels: Record<Stage, string> = {
  waiting: 'Waiting for its dependencies',
  work: 'Waiting for feedback',
  ai_review: 'AI review',
  human_review: 'Your review',
  publish: 'Publishing',
  published: 'Published',
};

/** Where another task is, as it reads beside its title. */
const stageLabels: Record<Stage, string> = {
  waiting: 'waiting',
  work: 'in progress',
  ai_review: 'in AI review',
  human_review: 'in your review',
  publish: 'publishing',
  published: 'published',
};

/** How a task stands: its label, and the class of the dot that shows it. */
function status(stage: Stage, state: JobState | null | undefined): { label: string; tone: string } {
  if (isRunning(state)) {
    return { label: runningLabels[stage], tone: 'running' };
  }
  if (state === 'failed') {
    return { label: 'Failed', tone: 'failed' };
  }
  if (state === 'cancelled') {
    return { label: 'Stopped', tone: 'stopped' };
  }
  return { label: idleLabels[stage], tone: stage === 'published' ? 'done' : 'waiting' };
}

/**
 * The person's tasks, which the service's worker runs, each job in a sandbox of its own: the agent
 * submits its work, which is reviewed as the task asks, then published as pull requests. This page
 * reads a task again while it runs.
 */
export function App() {
  const [summaries, setSummaries] = useState<readonly TaskSummary[]>([]);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [active, setActive] = useState<Task | null>(null);
  const [failure, setFailure] = useState<string | null>(null);

  const refreshList = useCallback(async () => {
    try {
      setSummaries(await listTasks());
    } catch (error) {
      setFailure(messageOf(error));
    }
  }, []);

  const refreshActive = useCallback(async (id: string) => {
    try {
      const task = await getTask(id);
      // Ignores an answer for a task that's no longer open
      setActive((current) => (current === null || current.id === id ? task : current));
      return task;
    } catch (error) {
      setFailure(messageOf(error));
      return null;
    }
  }, []);

  useEffect(() => {
    void refreshList();
  }, [refreshList]);

  // Opens the task chosen
  useEffect(() => {
    setActive(null);
    setFailure(null);
    if (activeId !== null) {
      void refreshActive(activeId);
    }
  }, [activeId, refreshActive]);

  // Follows the task while it runs, then shows the list its new order
  const running = active !== null && isRunning(latestOf(active)?.state);
  useEffect(() => {
    if (!running || activeId === null) {
      return;
    }
    const timer = setInterval(() => {
      void (async () => {
        const task = await refreshActive(activeId);
        if (task !== null && !isRunning(latestOf(task)?.state)) {
          void refreshList();
        }
      })();
    }, followInterval);
    return () => clearInterval(timer);
  }, [running, activeId, refreshActive, refreshList]);

  // Shows when other tasks end
  const anyRunning = summaries.some((summary) => isRunning(summary.state));
  useEffect(() => {
    if (!anyRunning) {
      return;
    }
    const timer = setInterval(() => void refreshList(), listInterval);
    return () => clearInterval(timer);
  }, [anyRunning, refreshList]);

  const act = async (action: () => Promise<unknown>) => {
    setFailure(null);
    try {
      await action();
    } catch (error) {
      setFailure(messageOf(error));
    }
  };

  const create = (description: string, options: TaskOptions) =>
    act(async () => {
      setActiveId(await createTask(description, options));
      await refreshList();
    });

  /** Does something to the open task, then reads it and the list again. */
  const onActive = (action: (id: string) => Promise<unknown>) =>
    act(async () => {
      if (active !== null) {
        await action(active.id);
        await refreshActive(active.id);
        await refreshList();
      }
    });

  const remove = (id: string) =>
    act(async () => {
      await deleteTask(id);
      if (activeId === id) {
        setActiveId(null);
      }
      await refreshList();
    });

  return (
    <div className="app">
      <aside className="sidebar">
        <button type="button" className="new-task" onClick={() => setActiveId(null)}>
          New task
        </button>
        <nav>
          {summaries.map((summary) => {
            const { label, tone } = status(summary.stage, summary.state);
            return (
              <div
                key={summary.id}
                className={`task-link${summary.id === activeId ? ' active' : ''}`}
              >
                <button type="button" onClick={() => setActiveId(summary.id)}>
                  <span className={`state-dot ${tone}`} aria-label={label} title={label} />
                  {summary.title}
                </button>
                <button
                  type="button"
                  className="remove"
                  aria-label={`Delete “${summary.title}”`}
                  title="Delete"
                  onClick={() => void remove(summary.id)}
                >
                  ×
                </button>
              </div>
            );
          })}
        </nav>
      </aside>
      <main className="task">
        {activeId === null ? (
          <NewTask
            tasks={summaries}
            onCreate={(description, options) => void create(description, options)}
          />
        ) : active === null ? (
          <div className="log empty" />
        ) : (
          <>
            <TaskHeader task={active} onOpen={setActiveId} />
            <Log jobs={active.jobs} />
            {latestOf(active)?.state === 'failed' && (
              <p className="failure">{latestOf(active)?.error ?? 'The job failed.'}</p>
            )}
            {active.stage === 'human_review' && !isRunning(latestOf(active)?.state) && (
              <Review task={active} onApprove={() => void onActive(approve)} />
            )}
            <Feedback
              task={active}
              onSend={(content) => void onActive((id) => sendFeedback(id, content))}
              onRetry={() => void onActive(retry)}
              onStop={() => void onActive(cancel)}
            />
          </>
        )}
        {failure !== null && <p className="failure">{failure}</p>}
      </main>
    </div>
  );
}

/** The task's latest job. */
const latestOf = (task: Task): Job | undefined => task.jobs.at(-1);

/** Where the work submitted to a task's branch shows, against the repository's default branch. */
const compareUrl = (repository: string, branch: string) =>
  `https://github.com/${repository}/compare/${branch}`;

/** The reviews a task's work goes through, as they read. */
function reviewsOf(task: Task): string {
  if (task.aiReview && task.humanReview) {
    return 'Reviewed by an AI, then by you, before it’s published';
  }
  if (task.aiReview) {
    return 'Reviewed by an AI before it’s published';
  }
  if (task.humanReview) {
    return 'Reviewed by you before it’s published';
  }
  return 'Published as soon as it’s submitted';
}

function TaskHeader({
  task,
  onOpen,
}: {
  readonly task: Task;
  readonly onOpen: (id: string) => void;
}) {
  const { label, tone } = status(task.stage, latestOf(task)?.state);
  return (
    <header className="task-header">
      <h1>
        {task.title}
        <span className={`state ${tone}`}>{label}</span>
      </h1>
      <ul className="repositories">
        {task.repositories.map((repository) => (
          <li key={repository.name}>
            <a href={`https://github.com/${repository.name}`} target="_blank" rel="noreferrer">
              {repository.name}
            </a>{' '}
            {repository.pullRequestUrl != null ? (
              <a href={repository.pullRequestUrl} target="_blank" rel="noreferrer">
                Pull request
              </a>
            ) : repository.title != null ? (
              <a href={compareUrl(repository.name, task.branch)} target="_blank" rel="noreferrer">
                Submitted work
              </a>
            ) : (
              <span className="muted">nothing submitted yet</span>
            )}
          </li>
        ))}
      </ul>
      <p className="muted">
        Submits to <code>{task.branch}</code>. {reviewsOf(task)}.
      </p>
      <Links label="Depends on" links={task.dependsOn} onOpen={onOpen} />
      <Links label="Needed by" links={task.dependents} onOpen={onOpen} />
    </header>
  );
}

/** Tasks related to the one seen, each with how it stands, opening it when chosen. */
function Links({
  label,
  links,
  onOpen,
}: {
  readonly label: string;
  readonly links: readonly TaskLink[];
  readonly onOpen: (id: string) => void;
}) {
  if (links.length === 0) {
    return null;
  }
  return (
    <p className="links">
      {label}:{' '}
      {links.map((link, index) => (
        <span key={link.id}>
          {index > 0 && ', '}
          <button type="button" className="link" onClick={() => onOpen(link.id)}>
            {link.title}
          </button>{' '}
          <span className="muted">({stageLabels[link.stage]})</span>
        </span>
      ))}
    </p>
  );
}

/** A tool call, named by its tool and its arguments, as briefly as they read. */
function describe(call: ToolCall): string {
  try {
    const args: unknown = JSON.parse(call.function.arguments);
    if (typeof args === 'object' && args !== null) {
      const values = Object.entries(args)
        .filter(([name]) => name !== 'content' && name !== 'description')
        .map(([, value]) => String(value));
      return `${call.function.name}(${values.join(', ')})`;
    }
  } catch {
    // Shown as the model wrote it
  }
  return `${call.function.name}(${call.function.arguments})`;
}

/** What a running job is doing while its agent isn't writing or calling a tool. */
function progressOf(job: Job): string {
  if (job.state === 'queued') {
    return 'Waiting for a worker…';
  }
  if (job.step !== undefined) {
    return `${job.step}…`;
  }
  return job.kind === 'publish' ? 'Publishing…' : 'Thinking…';
}

/** What a job is, as its log is headed. */
function headingOf(job: Job): string {
  switch (job.kind) {
    case 'work':
      return 'Work';
    case 'review':
      return job.approved === true
        ? 'AI review: approved'
        : job.approved === false
          ? 'AI review: changes asked for'
          : 'AI review';
    case 'publish':
      return job.state === 'done' ? 'Published' : 'Publishing';
  }
}

/** What the task's jobs did, in order, following the one running. */
function Log({ jobs }: { readonly jobs: readonly Job[] }) {
  const end = useRef<HTMLDivElement>(null);

  // Follows the run as it goes
  useEffect(() => {
    end.current?.scrollIntoView({ block: 'end' });
  }, [jobs]);

  return (
    <div className="log">
      {jobs.map((job, index) => (
        <section key={index} className="job">
          <h2 className="job-heading">{headingOf(job)}</h2>
          <JobLog job={job} />
        </section>
      ))}
      <div ref={end} />
    </div>
  );
}

/**
 * What a job's agent did: the description or feedback that started it, or what a reviewer was
 * asked, what it said, and the tools it called.
 */
function JobLog({ job }: { readonly job: Job }) {
  const { messages } = job;

  const results = new Map(
    messages
      .filter((message) => message.role === 'tool')
      .map((message) => [message.tool_call_id, message.content ?? '']),
  );

  // Whether the last call of a tool is still running
  const calling = messages.some((message) =>
    message.tool_calls?.some((call) => !results.has(call.id)),
  );

  return (
    <>
      {messages.map((message, index) =>
        message.role === 'tool' ? null : (
          <div key={index} className="turn">
            {message.content !== undefined &&
              (job.kind === 'review' && message.role === 'user' ? (
                <details className="tool-call">
                  <summary>What the reviewer was asked</summary>
                  <pre>{message.content}</pre>
                </details>
              ) : (
                <div className={`message ${message.role}`}>{message.content}</div>
              ))}
            {message.tool_calls?.map((call) => (
              <ToolCallView key={call.id} call={call} result={results.get(call.id)} />
            ))}
          </div>
        ),
      )}
      {isRunning(job.state) &&
        (job.partial !== undefined && job.partial !== '' ? (
          <div className="message assistant">{job.partial}</div>
        ) : (
          // A tool that's running shows as such
          !calling && <div className="message assistant muted">{progressOf(job)}</div>
        ))}
    </>
  );
}

/** A call of a tool, and what it answered, once it did. */
function ToolCallView({
  call,
  result,
}: {
  readonly call: ToolCall;
  readonly result: string | undefined;
}) {
  // A review's conclusion reads in full
  if (call.function.name === 'approve' || call.function.name === 'request_changes') {
    let text = call.function.arguments;
    try {
      const args: unknown = JSON.parse(call.function.arguments);
      if (typeof args === 'object' && args !== null) {
        text = Object.values(args).map(String).join('\n');
      }
    } catch {
      // Shown as the model wrote it
    }
    return <div className="message assistant verdict">{text}</div>;
  }

  return (
    <details className="tool-call">
      <summary>
        {describe(call)}
        {result === undefined && ' …'}
      </summary>
      <pre>{result ?? 'Running…'}</pre>
    </details>
  );
}

/** Asks the person to review the work submitted, and approve it to publish it. */
function Review({ task, onApprove }: { readonly task: Task; readonly onApprove: () => void }) {
  const submitted = task.repositories.filter((repository) => repository.title != null);
  return (
    <div className="review">
      <p>
        <strong>Your review.</strong> Approve the work to publish it as pull requests, or send
        feedback to have the agent change it.
      </p>
      <ul>
        {submitted.map((repository) => (
          <li key={repository.name}>
            <a href={compareUrl(repository.name, task.branch)} target="_blank" rel="noreferrer">
              {repository.name}: {repository.title}
            </a>
          </li>
        ))}
      </ul>
      <button type="button" onClick={onApprove}>
        Approve and publish
      </button>
    </div>
  );
}

function NewTask({
  tasks,
  onCreate,
}: {
  /** The tasks it may depend on. */
  readonly tasks: readonly TaskSummary[];
  readonly onCreate: (description: string, options: TaskOptions) => void;
}) {
  const [description, setDescription] = useState('');
  const [aiReview, setAiReview] = useState(false);
  const [humanReview, setHumanReview] = useState(false);
  const [dependsOn, setDependsOn] = useState<readonly string[]>([]);

  return (
    <form
      className="new-task-form"
      onSubmit={(event) => {
        event.preventDefault();
        if (description.trim() !== '') {
          onCreate(description.trim(), { aiReview, humanReview, dependsOn });
        }
      }}
    >
      <h1>New task</h1>
      <p className="muted">
        Describe a change, linking the repositories it&apos;s in, like
        https://github.com/owner/name. It runs in a sandbox of its own, and its work is published as
        a pull request in each, after the reviews you choose.
      </p>
      <textarea
        autoFocus
        value={description}
        onChange={(event) => setDescription(event.target.value)}
        rows={12}
        placeholder="Fix the flaky login test in https://github.com/owner/name"
      />
      <div className="options">
        <label>
          <input
            type="checkbox"
            checked={aiReview}
            onChange={(event) => setAiReview(event.target.checked)}
          />{' '}
          Have an AI review it
        </label>
        <label>
          <input
            type="checkbox"
            checked={humanReview}
            onChange={(event) => setHumanReview(event.target.checked)}
          />{' '}
          Let me review it before it&apos;s published
        </label>
      </div>
      {tasks.length > 0 && (
        <fieldset className="options">
          <legend>Depends on: it starts once these are published, building on their work</legend>
          {tasks.map((task) => (
            <label key={task.id}>
              <input
                type="checkbox"
                checked={dependsOn.includes(task.id)}
                onChange={(event) =>
                  setDependsOn((current) =>
                    event.target.checked
                      ? [...current, task.id]
                      : current.filter((id) => id !== task.id),
                  )
                }
              />{' '}
              {task.title} <span className="muted">({stageLabels[task.stage]})</span>
            </label>
          ))}
        </fieldset>
      )}
      <button type="submit" disabled={description.trim() === ''}>
        Run
      </button>
    </form>
  );
}

/** Stops a running task; asks for feedback on one that's not, to have its agent work on it again. */
function Feedback({
  task,
  onSend,
  onRetry,
  onStop,
}: {
  readonly task: Task;
  readonly onSend: (content: string) => void;
  readonly onRetry: () => void;
  readonly onStop: () => void;
}) {
  const [text, setText] = useState('');
  const state = latestOf(task)?.state;

  if (task.stage === 'waiting') {
    return (
      <div className="composer muted">
        Its agent starts once the tasks it depends on are published.
      </div>
    );
  }

  if (isRunning(state)) {
    return (
      <div className="composer">
        <button type="button" onClick={onStop}>
          Stop
        </button>
      </div>
    );
  }

  const submit = () => {
    if (text.trim() === '') {
      return;
    }
    onSend(text.trim());
    setText('');
  };

  return (
    <form
      className="composer"
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      <textarea
        value={text}
        onChange={(event) => setText(event.target.value)}
        onKeyDown={(event) => {
          // Enter sends, Shift+Enter starts a new line
          if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
            event.preventDefault();
            submit();
          }
        }}
        placeholder="Feedback, to have the agent work on it again (Shift+Enter for a new line)"
        rows={3}
      />
      {(state === 'failed' || state === 'cancelled') && (
        <button type="button" onClick={onRetry}>
          Try again
        </button>
      )}
      <button type="submit" disabled={text.trim() === ''}>
        Send
      </button>
    </form>
  );
}
