import { useEffect, useRef, useState } from 'react';
import {
  type CycleState,
  type Job,
  type Stage,
  type Task,
  type TaskLink,
  type ToolCall,
  isRunning,
} from './api.ts';
import { taskStatus } from './status.ts';

/** Where another task is, as it reads beside its title. */
const stageLabels: Record<Stage, string> = {
  draft: 'draft',
  waiting: 'waiting',
  work: 'in progress',
  ai_review: 'in AI review',
  human_review: 'in your review',
  publish: 'publishing',
  published: 'published',
};

/**
 * A task of a cycle that runs or ran: what its jobs did, with what the person can do about it while
 * it's in the current cycle, i.e. approve its work, send its agent feedback, stop its job, or try it
 * again.
 */
export function TaskRun({
  task,
  cycle,
  onOpen,
  onApprove,
  onSend,
  onRetry,
  onStop,
}: {
  readonly task: Task;
  /** The state of its cycle. */
  readonly cycle: CycleState;
  readonly onOpen: (id: string) => void;
  readonly onApprove: () => void;
  readonly onSend: (content: string) => void;
  readonly onRetry: () => void;
  readonly onStop: () => void;
}) {
  const latest = latestOf(task);
  const actionable = cycle === 'running' || cycle === 'done';
  return (
    <>
      <TaskHeader task={task} cycle={cycle} onOpen={onOpen} />
      <Log jobs={task.jobs} follow />
      {latest?.state === 'failed' && <p className="failure">{latest.error ?? 'The job failed.'}</p>}
      {actionable && task.stage === 'human_review' && !isRunning(latest?.state) && (
        <Review task={task} onApprove={onApprove} />
      )}
      {actionable && <Feedback task={task} onSend={onSend} onRetry={onRetry} onStop={onStop} />}
    </>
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
  cycle,
  onOpen,
}: {
  readonly task: Task;
  readonly cycle: CycleState;
  readonly onOpen: (id: string) => void;
}) {
  const { label, tone } = taskStatus(task.stage, latestOf(task)?.state, cycle);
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
  if (job.step != null) {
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

/** What the task's jobs did, in order, following the one running if [follow] says so. */
export function Log({ jobs, follow }: { readonly jobs: readonly Job[]; readonly follow: boolean }) {
  const end = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (follow) {
      end.current?.scrollIntoView({ block: 'end' });
    }
  }, [jobs, follow]);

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
        (job.partial != null && job.partial !== '' ? (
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

  if (task.stage === 'published') {
    return null;
  }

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
