import './App.css';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  type Job,
  type JobState,
  type Message,
  type Task,
  type TaskSummary,
  type ToolCall,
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

const stateLabels: Record<JobState, string> = {
  queued: 'Queued',
  running: 'Running',
  done: 'Done',
  failed: 'Failed',
  cancelled: 'Stopped',
};

/**
 * The person's tasks, which the service's worker runs, each in a sandbox of its own, publishing
 * what it does as pull requests. This page reads a task again while it runs.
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
  const running = active !== null && isRunning(active.job?.state);
  useEffect(() => {
    if (!running || activeId === null) {
      return;
    }
    const timer = setInterval(() => {
      void (async () => {
        const task = await refreshActive(activeId);
        if (task !== null && !isRunning(task.job?.state)) {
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

  const create = (description: string) =>
    act(async () => {
      setActiveId(await createTask(description));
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
          {summaries.map((summary) => (
            <div
              key={summary.id}
              className={`task-link${summary.id === activeId ? ' active' : ''}`}
            >
              <button type="button" onClick={() => setActiveId(summary.id)}>
                {summary.state != null && (
                  <span
                    className={`state-dot ${summary.state}`}
                    aria-label={stateLabels[summary.state]}
                    title={stateLabels[summary.state]}
                  />
                )}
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
          ))}
        </nav>
      </aside>
      <main className="task">
        {activeId === null ? (
          <NewTask onCreate={(description) => void create(description)} />
        ) : active === null ? (
          <div className="log empty" />
        ) : (
          <>
            <TaskHeader task={active} />
            <Log
              messages={active.messages}
              job={active.job !== null && isRunning(active.job.state) ? active.job : null}
            />
            {active.job?.state === 'failed' && (
              <p className="failure">{active.job.error ?? 'The run failed.'}</p>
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

function TaskHeader({ task }: { readonly task: Task }) {
  const state = task.job?.state;
  return (
    <header className="task-header">
      <h1>
        {task.title}
        {state !== undefined && <span className={`state ${state}`}>{stateLabels[state]}</span>}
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
            ) : (
              <span className="muted">not published yet</span>
            )}
          </li>
        ))}
      </ul>
      <p className="muted">
        Publishes to <code>{task.branch}</code>
      </p>
    </header>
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

/** What a run is doing while the agent isn't writing or calling a tool. */
function status(job: Job): string {
  if (job.state === 'queued') {
    return 'Waiting for a worker…';
  }
  return job.step === undefined ? 'Thinking…' : `${job.step}…`;
}

/** What the agent did: the description and feedback, what it said, and the tools it called. */
function Log({
  messages,
  job,
}: {
  readonly messages: readonly Message[];
  /** The run, if one is going. */
  readonly job: Job | null;
}) {
  const end = useRef<HTMLDivElement>(null);

  // Follows the run as it goes
  useEffect(() => {
    end.current?.scrollIntoView({ block: 'end' });
  }, [messages, job]);

  const results = new Map(
    messages
      .filter((message) => message.role === 'tool')
      .map((message) => [message.tool_call_id, message.content ?? '']),
  );

  // Whether the last call of a tool is still running
  const running = messages.some((message) =>
    message.tool_calls?.some((call) => !results.has(call.id)),
  );

  return (
    <div className="log">
      {messages.map((message, index) =>
        message.role === 'tool' ? null : (
          <div key={index} className="turn">
            {message.content !== undefined && (
              <div className={`message ${message.role}`}>{message.content}</div>
            )}
            {message.tool_calls?.map((call) => (
              <details key={call.id} className="tool-call">
                <summary>
                  {describe(call)}
                  {!results.has(call.id) && ' …'}
                </summary>
                <pre>{results.get(call.id) ?? 'Running…'}</pre>
              </details>
            ))}
          </div>
        ),
      )}
      {job !== null &&
        (job.partial !== undefined && job.partial !== '' ? (
          <div className="message assistant">{job.partial}</div>
        ) : (
          // A tool that's running shows as such
          !running && <div className="message assistant muted">{status(job)}</div>
        ))}
      <div ref={end} />
    </div>
  );
}

function NewTask({ onCreate }: { readonly onCreate: (description: string) => void }) {
  const [description, setDescription] = useState('');

  return (
    <form
      className="new-task-form"
      onSubmit={(event) => {
        event.preventDefault();
        if (description.trim() !== '') {
          onCreate(description.trim());
        }
      }}
    >
      <h1>New task</h1>
      <p className="muted">
        Describe a change, linking the repositories it&apos;s in, like
        https://github.com/owner/name. It runs in a sandbox of its own, and is published as a pull
        request in each.
      </p>
      <textarea
        autoFocus
        value={description}
        onChange={(event) => setDescription(event.target.value)}
        rows={12}
        placeholder="Fix the flaky login test in https://github.com/owner/name"
      />
      <button type="submit" disabled={description.trim() === ''}>
        Run
      </button>
    </form>
  );
}

/** Stops a running task; asks for feedback on one that's over, to run it again with. */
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
  const state = task.job?.state;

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
        placeholder="Feedback, to run the task again with (Shift+Enter for a new line)"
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
