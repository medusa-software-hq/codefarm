import { useState } from 'react';
import { type Job, type Message, type Task, type ToolCall, cancel, retry } from '../api.ts';
import { isLive, stepsOf, subjectOf, verdictOf } from '../model/log.ts';
import { Markdown } from '../ui/Markdown.tsx';
import { Dot } from '../ui/Status.tsx';
import { Action } from '../ui/Tip.tsx';

/** How the service tells an agent that its task's description changed. */
const taskChangedLead = 'The task changed, it now reads:';

/**
 * What a task's jobs did, in order: each run of its agent, with what started it, each AI review,
 * with its verdict, and publishing; then what's running now, with the button that stops it, or the
 * one that tries the last job again.
 */
export function RunLog({
  task,
  activity,
  blocked,
  act,
}: {
  readonly task: Task;
  /** What its job is doing now, in a few words, while one runs. */
  readonly activity: string | null;
  /** Why its jobs can't be tried again now, or null when they can. */
  readonly blocked: string | null;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const latest = task.jobs.at(-1);
  let runs = 0;
  return (
    <div className="run-log">
      {task.jobs.map((job, index) => {
        if (job.kind === 'work') {
          runs += 1;
        }
        return (
          <section key={index} className="run-job">
            {job.kind === 'work' && <WorkStart job={job} run={runs} task={task} />}
            {job.kind === 'review' && <ReviewVerdict job={job} activity={activity} />}
            {job.kind === 'publish' && <div className="run-divider">Publishing</div>}

            {job.kind !== 'review' && <JobMessages job={job} />}

            {job.kind === 'publish' && job.state === 'done' && (
              <ul className="run-pull-requests">
                {task.repositories.map(
                  (repository) =>
                    repository.pullRequestUrl && (
                      <li key={repository.name}>
                        <span className="repository">{repository.name}</span>
                        <a href={repository.pullRequestUrl} target="_blank" rel="noreferrer">
                          {repository.title ?? 'Pull request'} ↗
                        </a>
                      </li>
                    ),
                )}
              </ul>
            )}
            {job.state === 'cancelled' && <div className="run-divider">Stopped</div>}
            {job.error && job.kind !== 'review' && <p className="run-error">{job.error}</p>}
          </section>
        );
      })}

      {latest !== undefined && isLive(latest) && (
        <div className="run-now">
          <Dot tone="running" />
          <span className="live-line">{activity ?? 'Working…'}</span>
          <button onClick={() => void act(() => cancel(task.id))}>■ Stop</button>
        </div>
      )}
      {(latest?.state === 'failed' || latest?.state === 'cancelled') && (
        <div className="run-now">
          <span className="spacer" />
          <Action
            className="primary"
            blocked={blocked}
            tip={
              latest.state === 'failed'
                ? 'Runs the step that failed again.'
                : 'Carries on where it stopped.'
            }
            onClick={() => void act(() => retry(task.id))}
          >
            {latest.state === 'failed' ? '↻ Try again' : '↻ Carry on'}
          </Action>
        </div>
      )}
    </div>
  );
}

/** What started a run of the agent: the task's definition, a change to it, or feedback. */
function WorkStart({
  job,
  run,
  task,
}: {
  readonly job: Job;
  readonly run: number;
  readonly task: Task;
}) {
  const prompt = job.messages[0]?.role === 'user' ? (job.messages[0].content ?? '') : null;
  return (
    <>
      <div className="run-divider">Agent{run > 1 ? ` · run ${run}` : ''}</div>
      {prompt === null ? (
        <p className="run-note">Carried on where it left off.</p>
      ) : prompt === task.description ? (
        <p className="run-note">Started from the task’s definition.</p>
      ) : prompt.startsWith(taskChangedLead) ? (
        <p className="run-note">Told that the task changed.</p>
      ) : (
        <div className="run-bubble">
          <Markdown text={prompt} />
        </div>
      )}
    </>
  );
}

/** An AI's review: its verdict, and how it came to it, folded away. */
function ReviewVerdict({ job, activity }: { readonly job: Job; readonly activity: string | null }) {
  const [open, setOpen] = useState(false);
  const verdict = verdictOf(job);
  const tone = isLive(job)
    ? 'running'
    : job.state === 'failed'
      ? 'failed'
      : job.approved === false
        ? 'changes'
        : job.approved === true
          ? 'approved'
          : 'stopped';
  const headline = {
    running: 'Reviewing…',
    failed: 'The review failed',
    changes: 'Changes requested',
    approved: 'Approved',
    stopped: 'The review stopped',
  }[tone];
  return (
    <>
      <div className="run-divider">AI review</div>
      <article className={`review-card ${tone}`}>
        <header className="review-card-verdict">{headline}</header>
        {tone === 'running' ? (
          <p className="live-line">{activity ?? 'Working…'}</p>
        ) : verdict !== null ? (
          <Markdown text={verdict} />
        ) : (
          job.error && <p className="error">{job.error}</p>
        )}
        <footer>
          <button className="small" onClick={() => setOpen(!open)}>
            {open ? 'Hide how it reviewed' : `See how it reviewed (${stepsOf(job)} steps)`}
          </button>
        </footer>
      </article>
      {open && <JobMessages job={job} />}
    </>
  );
}

/** What the agent of [job] said and did, after what started it, and what it's writing now. */
function JobMessages({ job }: { readonly job: Job }) {
  const results = new Map(
    job.messages
      .filter((message) => message.role === 'tool')
      .map((message) => [message.tool_call_id, message.content]),
  );
  return (
    <>
      {job.messages.slice(job.messages[0]?.role === 'user' ? 1 : 0).map((message, index) => (
        <MessageView key={index} message={message} results={results} />
      ))}
      {job.partial && <Markdown className="run-said streaming" text={job.partial} />}
      {job.step && <p className="run-note">{job.step}…</p>}
    </>
  );
}

function MessageView({
  message,
  results,
}: {
  readonly message: Message;
  readonly results: ReadonlyMap<string | undefined, string | undefined>;
}) {
  switch (message.role) {
    case 'tool':
      return null;
    case 'user':
      return (
        <div className="run-bubble">
          <Markdown text={message.content ?? ''} />
        </div>
      );
    case 'assistant':
      return (
        <>
          {message.content && <Markdown className="run-said" text={message.content} />}
          {message.tool_calls?.map((call) => (
            <ToolView key={call.id} call={call} result={results.get(call.id)} />
          ))}
        </>
      );
  }
}

/** A tool the agent called, and what it answered, folded away. */
function ToolView({
  call,
  result,
}: {
  readonly call: ToolCall;
  readonly result: string | undefined;
}) {
  return (
    <details className="run-tool">
      <summary>
        <code className="run-tool-name">{call.function.name}</code>
        <code className="run-tool-subject">{subjectOf(call)}</code>
        {result === undefined && <span className="spinner" />}
      </summary>
      {result !== undefined && <pre>{result}</pre>}
    </details>
  );
}
