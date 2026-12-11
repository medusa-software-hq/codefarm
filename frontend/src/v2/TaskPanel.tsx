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
import { lastWords, shortName, statusOf, taskStatus, verdictOf } from './model.ts';
import { TaskDialog } from './NewTask.tsx';

type Tab = 'definition' | 'run';
type SectionId = 'work' | 'ai' | 'you' | 'publish';

/** A round of the AI's review: its review, and the agent's work on what it asked for. */
type AiRound = { readonly review: Job; readonly responses: Job[] };

/**
 * A round of the person's review: what was submitted to them, and then either what they asked
 * for and the agent's work on it, their approval, or nothing yet.
 */
type HumanRound = {
  readonly revision: number | null;
  readonly submitted: Job | undefined;
  /** The person's questions, each the agent's answer to it, which keep the round open. */
  readonly questions: Job[];
  feedback?: Job;
  readonly responses: Job[];
  approved?: Job;
};

/** A task's jobs, sorted into the timeline's sections by what started each. */
type Timeline = {
  readonly initial: Job[];
  readonly ai: AiRound[];
  readonly you: HumanRound[];
  readonly publish: Job[];
};

function timelineOf(task: Task): Timeline {
  const timeline: { initial: Job[]; ai: AiRound[]; you: HumanRound[]; publish: Job[] } = {
    initial: [],
    ai: [],
    you: [],
    publish: [],
  };
  let bucket = timeline.initial;
  let lastWork: Job | undefined;
  let open: HumanRound | null = null;
  const latestRevision = () => task.revisions?.at(-1)?.number ?? null;
  const openRound = (): HumanRound => {
    open ??= {
      revision: lastWork?.produced ?? latestRevision(),
      submitted: lastWork,
      questions: [],
      responses: [],
    };
    if (!timeline.you.includes(open)) {
      timeline.you.push(open);
    }
    return open;
  };
  for (const job of task.jobs) {
    if (job.kind === 'review') {
      const round = { review: job, responses: [] };
      timeline.ai.push(round);
      bucket = round.responses;
    } else if (job.kind === 'publish') {
      if (job.trigger === 'approved' && timeline.publish.length === 0) {
        openRound().approved = job;
        open = null;
      }
      timeline.publish.push(job);
    } else if (job.trigger === 'question') {
      openRound().questions.push(job);
    } else if (job.trigger === 'human_review') {
      const round = openRound();
      round.feedback = job;
      round.responses.push(job);
      open = null;
      bucket = round.responses;
      lastWork = job;
    } else {
      bucket.push(job);
      lastWork = job;
    }
  }
  if (task.stage === 'human_review') {
    openRound();
  }
  return timeline;
}

const isLive = (job: Job | undefined) => job?.state === 'running' || job?.state === 'queued';

type Tone = 'done' | 'running' | 'attention' | 'failed' | 'later';

const toneOfJobs = (jobs: readonly Job[]): Tone => {
  const last = jobs.at(-1);
  if (last === undefined) {
    return 'later';
  }
  if (isLive(last)) {
    return 'running';
  }
  if (last.state === 'failed') {
    return 'failed';
  }
  if (last.state === 'cancelled') {
    return 'attention';
  }
  return 'done';
};

/** Each section of the timeline, how it stands, and how many rounds it had. */
function sectionsOf(task: Task, timeline: Timeline, cycle: Cycle) {
  const status = taskStatus(task, cycle.state);
  const lastJob = task.jobs.at(-1);
  const inInitial = timeline.ai.length === 0 && timeline.you.length === 0;
  const sections: { id: SectionId; label: string; tone: Tone; rounds?: number }[] = [];

  let work = toneOfJobs(timeline.initial);
  if (status.ask === 'question' && inInitial) {
    work = 'attention';
  }
  sections.push({ id: 'work', label: 'Initial work', tone: work });

  if (task.aiReview) {
    const round = timeline.ai.at(-1);
    let tone: Tone = 'later';
    if (round !== undefined) {
      if (isLive(round.review)) {
        tone = 'running';
      } else if (round.review.state === 'failed') {
        tone = 'failed';
      } else if (round.responses.length > 0 && round.responses.at(-1) === lastJob) {
        tone = toneOfJobs(round.responses);
      } else {
        tone = 'done';
      }
    }
    sections.push({ id: 'ai', label: 'AI review', tone, rounds: timeline.ai.length });
  }

  if (task.humanReview) {
    const round = timeline.you.at(-1);
    let tone: Tone = 'later';
    if (round !== undefined) {
      if (round.approved !== undefined) {
        tone = 'done';
      } else if (round.feedback === undefined) {
        tone = isLive(round.questions.at(-1)) ? 'running' : 'attention';
      } else {
        tone = round.responses.at(-1) === lastJob ? toneOfJobs(round.responses) : 'done';
      }
    }
    sections.push({ id: 'you', label: 'Your review', tone, rounds: timeline.you.length });
  }

  sections.push({
    id: 'publish',
    label: 'Publish',
    tone: task.stage === 'published' ? 'done' : toneOfJobs(timeline.publish),
  });
  return sections;
}

/** The section of the timeline the task is at now. */
function currentSection(task: Task, timeline: Timeline): SectionId {
  if (task.stage === 'publish' || task.stage === 'published') {
    return 'publish';
  }
  if (task.stage === 'human_review') {
    return 'you';
  }
  if (task.stage === 'ai_review') {
    return 'ai';
  }
  const last = task.jobs.at(-1);
  if (last?.trigger === 'question') {
    return 'you';
  }
  if (last?.trigger === 'ai_review') {
    return 'ai';
  }
  if (last?.trigger === 'human_review' || timeline.you.length > 0) {
    return 'you';
  }
  return 'work';
}

const time = (iso: string | null | undefined) =>
  iso ? new Date(iso).toLocaleString([], { dateStyle: 'medium', timeStyle: 'short' }) : '';

/**
 * A task beside its cycle: its title and pull requests, then its definition, read-only, or its
 * run, a timeline whose sections are tabs: the initial work, each round of the AI's review and of
 * the person's, and publishing.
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
  const [section, setSection] = useState<SectionId | null>(null);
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
      // Follows the task to wherever that took it
      setSection(null);
    } catch (error) {
      onError(error);
    }
  };

  if (task === null || cycle === null) {
    return <aside className="v2-panel">Loading…</aside>;
  }

  const status = taskStatus(task, cycle.state);
  const editable = task.stage === 'draft' && (cycle.state === 'editing' || cycle.state === 'draft');
  const shown: Tab = tab ?? (task.jobs.length > 0 ? 'run' : 'definition');
  const timeline = timelineOf(task);
  const at = currentSection(task, timeline);

  return (
    <aside className="v2-panel">
      <header className="v2-panel-header">
        <div className="v2-panel-heading">
          <div className={`v2-card-status ${status.tone}`}>
            <span className={`v2-dot ${status.tone}`} />
            {status.label}
            {status.ask !== undefined && (shown !== 'run' || section !== null) && (
              <button
                className="v2-go"
                onClick={() => {
                  setTab('run');
                  setSection(null);
                }}
              >
                Go there →
              </button>
            )}
          </div>
          <h2>{task.title}</h2>
        </div>
        <button className="v2-icon-button" onClick={onClose} title="Close (Esc)">
          ×
        </button>
      </header>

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
      ) : task.jobs.length === 0 && task.stage !== 'human_review' ? (
        <div className="v2-tab-body">
          <div className="v2-empty small">
            {task.stage === 'waiting'
              ? `Starts once ${task.dependsOn
                  .filter((link) => link.stage !== 'published')
                  .map((link) => `“${link.title}”`)
                  .join(' and ')} ${task.dependsOn.length === 1 ? 'is' : 'are'} published.`
              : 'Not started. Its agent starts once the cycle runs and the tasks it depends on are published.'}
          </div>
        </div>
      ) : (
        <Run
          task={task}
          cycle={cycle}
          timeline={timeline}
          section={section ?? at}
          onSection={(next) => setSection(next === at ? null : next)}
          act={act}
        />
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

/** The run: the timeline, whose sections are tabs, and the section picked. */
function Run({
  task,
  cycle,
  timeline,
  section,
  onSection,
  act,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly timeline: Timeline;
  readonly section: SectionId;
  readonly onSection: (section: SectionId) => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const sections = sectionsOf(task, timeline, cycle);
  const lastJob = task.jobs.at(-1);
  return (
    <div className="v2-run">
      <ol className="v2-timeline" role="tablist">
        {sections.map((item) => (
          <li key={item.id}>
            <button
              role="tab"
              className={`${item.tone}${section === item.id ? ' active' : ''}`}
              onClick={() => onSection(item.id)}
            >
              <span className="v2-timeline-bar" />
              <span className="v2-timeline-label">
                {item.label}
                {(item.rounds ?? 0) > 1 && (
                  <span className="v2-timeline-rounds">×{item.rounds}</span>
                )}
              </span>
            </button>
          </li>
        ))}
      </ol>

      <div className="v2-tab-body">
        {section === 'work' && (
          <WorkLog
            jobs={timeline.initial}
            latest={lastJob}
            task={task}
            act={act}
            canAnswer={timeline.ai.length === 0 && timeline.you.length === 0}
          />
        )}
        {section === 'ai' && (
          <AiReview task={task} rounds={timeline.ai} latest={lastJob} act={act} />
        )}
        {section === 'you' && (
          <YourReview
            task={task}
            rounds={timeline.you}
            ai={timeline.ai}
            latest={lastJob}
            act={act}
          />
        )}
        {section === 'publish' && <Publish task={task} jobs={timeline.publish} act={act} />}
      </div>
    </div>
  );
}

/** ‹ Round 2 of 3 ›, for a section with rounds. */
function Rounds({
  count,
  index,
  onIndex,
  label = 'Round',
}: {
  readonly count: number;
  readonly index: number;
  readonly onIndex: (index: number) => void;
  readonly label?: string;
}) {
  if (count <= 1) {
    return null;
  }
  return (
    <div className="v2-rounds">
      <button disabled={index === 0} onClick={() => onIndex(index - 1)} title="Previous round">
        ‹
      </button>
      <span>
        {label} {index + 1} <span className="v2-muted">of {count}</span>
      </span>
      <button disabled={index === count - 1} onClick={() => onIndex(index + 1)} title="Next round">
        ›
      </button>
      {index !== count - 1 && (
        <button className="v2-rounds-latest" onClick={() => onIndex(count - 1)}>
          Latest
        </button>
      )}
    </div>
  );
}

/** Which round is shown: the latest, unless the person browsed back. */
function useRound(count: number) {
  const [picked, setPicked] = useState<number | null>(null);
  const index = picked !== null && picked < count ? picked : Math.max(0, count - 1);
  return [index, (next: number) => setPicked(next === count - 1 ? null : next)] as const;
}

const startLabels: Partial<Record<NonNullable<Job['trigger']>, string>> = {
  retry: 'Tried again',
  ai_review: 'Working on the AI review’s feedback',
  human_review: 'Working on your feedback',
};

/**
 * The agent's work, as a conversation: what it said and the tools it ran, job after job, with
 * the person's answers between, and the box to answer it, or to stop or retry it, at the end.
 */
function WorkLog({
  jobs,
  latest,
  task,
  act,
  canAnswer = false,
}: {
  readonly jobs: readonly Job[];
  readonly latest: Job | undefined;
  readonly task: Task;
  readonly act?: (action: () => Promise<unknown>) => Promise<void>;
  readonly canAnswer?: boolean;
}) {
  const [reply, setReply] = useState('');
  if (jobs.length === 0) {
    return <div className="v2-empty small">Nothing yet.</div>;
  }
  const last = jobs.at(-1)!;
  const isLatest = last === latest;
  const asking =
    canAnswer && isLatest && last.kind === 'work' && last.state === 'done' && task.stage === 'work';

  return (
    <div className="v2-chat">
      {jobs.map((job, index) => {
        const results = new Map(
          job.messages
            .filter((message) => message.role === 'tool')
            .map((message) => [message.tool_call_id, message.content]),
        );
        return (
          <div key={index} className="v2-chat-job">
            {job.trigger === 'start' ? (
              <div className="v2-chat-divider">
                Started from the task’s definition · {time(job.startedAt)}
              </div>
            ) : job.trigger === 'answer' || job.trigger === 'feedback' ? (
              <div className="v2-bubble you">
                <div className="v2-bubble-who">You · {time(job.startedAt)}</div>
                <Markdown text={job.messages[0]?.content ?? ''} />
              </div>
            ) : job.trigger === 'question' ? null : job.kind === 'review' ? (
              <div className="v2-chat-divider">Reviewer started · {time(job.startedAt)}</div>
            ) : (
              <div className="v2-chat-divider">
                {startLabels[job.trigger ?? 'start'] ?? 'Started'} · {time(job.startedAt)}
              </div>
            )}
            {job.messages
              .slice(job.messages[0]?.role === 'user' ? 1 : 0)
              .map((message, position) => (
                <MessageView key={position} message={message} results={results} />
              ))}
            {job.partial && <Markdown className="v2-said streaming" text={job.partial} />}
            {job.step && <p className="v2-step">{job.step}…</p>}
            {job.state === 'cancelled' && <div className="v2-chat-divider">Stopped</div>}
            {job.produced != null && (
              <div className="v2-chat-divider done">
                ◆ Revision {job.produced} · CI green, sent to review
              </div>
            )}
            {job.error && (
              <div className="v2-chat-error">
                <span>{job.error}</span>
                {act !== undefined && job === latest && (
                  <button className="primary" onClick={() => void act(() => retry(task.id))}>
                    ↻ Try again
                  </button>
                )}
              </div>
            )}
          </div>
        );
      })}

      {act !== undefined && isLatest && isLive(last) && (
        <div className="v2-chat-live">
          <span className="v2-dot running" />
          <span className="v2-live">{liveLine(task)}</span>
          <button onClick={() => void act(() => cancel(task.id))}>■ Stop</button>
        </div>
      )}
      {act !== undefined && isLatest && last.state === 'cancelled' && (
        <div className="v2-chat-live">
          <button className="primary" onClick={() => void act(() => retry(task.id))}>
            ↻ Carry on
          </button>
        </div>
      )}

      {asking && act !== undefined && (
        <div className="v2-composer attention">
          <div className="v2-composer-hint">The agent is waiting for your answer</div>
          <textarea
            rows={3}
            placeholder="Answer the agent…"
            value={reply}
            onChange={(event) => setReply(event.target.value)}
            onKeyDown={(event) => {
              if (event.key === 'Enter' && (event.metaKey || event.ctrlKey) && reply.trim()) {
                void act(() => sendFeedback(task.id, reply));
              }
            }}
          />
          <div className="v2-composer-actions">
            <span className="v2-muted">⌘↵ to send</span>
            <button
              className="primary"
              disabled={!reply.trim()}
              onClick={() => void act(() => sendFeedback(task.id, reply))}
            >
              Reply
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

/** A dialog showing how a review came about: the reviewer's own work. */
function ProcessDialog({
  title,
  job,
  task,
  onClose,
}: {
  readonly title: string;
  readonly job: Job;
  readonly task: Task;
  readonly onClose: () => void;
}) {
  return (
    <div className="v2-modal-backdrop" onClick={onClose}>
      <div className="v2-modal" role="dialog" onClick={(event) => event.stopPropagation()}>
        <div className="v2-modal-head">
          <h2>{title}</h2>
          <button className="v2-icon-button" onClick={onClose}>
            ×
          </button>
        </div>
        <WorkLog jobs={[job]} latest={undefined} task={task} />
      </div>
    </div>
  );
}

/** The AI's review, round by round: its verdict in full, and the agent's work on it. */
function AiReview({
  task,
  rounds,
  latest,
  act,
}: {
  readonly task: Task;
  readonly rounds: readonly AiRound[];
  readonly latest: Job | undefined;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [index, setIndex] = useRound(rounds.length);
  const [inspecting, setInspecting] = useState(false);
  const round = rounds[index];
  if (round === undefined) {
    return (
      <div className="v2-empty small">
        Once the agent submits its work, an AI reviews it before{' '}
        {task.humanReview ? 'you do' : 'it’s published'}.
      </div>
    );
  }
  const review = round.review;
  const verdict = verdictOf(review);
  const reviewing = isLive(review);
  return (
    <>
      <Rounds count={rounds.length} index={index} onIndex={setIndex} />
      <RevisionView task={task} number={review.revision} />
      <article
        className={`v2-review ${reviewing ? 'running' : review.approved === false ? 'changes' : review.state === 'failed' ? 'failed' : 'approved'}`}
      >
        <header>
          <span className="v2-review-verdict">
            {reviewing
              ? 'Reviewing…'
              : review.state === 'failed'
                ? 'The review failed'
                : review.approved === false
                  ? 'Changes requested'
                  : 'Approved'}
          </span>
          <span className="v2-muted">{time(review.endedAt ?? review.startedAt)}</span>
        </header>
        {reviewing ? (
          <p className="v2-live">{liveLine(task)}</p>
        ) : verdict !== null ? (
          <Markdown text={verdict} />
        ) : (
          review.error && <p className="v2-error">{review.error}</p>
        )}
        <footer>
          <button onClick={() => setInspecting(true)}>
            {reviewing ? 'Watch the reviewer' : 'See how it reviewed'} (
            {review.messages.flatMap((message) => message.tool_calls ?? []).length} steps)
          </button>
          {review.state === 'failed' && review === latest && (
            <button className="primary" onClick={() => void act(() => retry(task.id))}>
              ↻ Review again
            </button>
          )}
        </footer>
      </article>

      {round.responses.length > 0 && (
        <>
          <h3 className="v2-run-heading">The agent’s response</h3>
          <WorkLog jobs={round.responses} latest={latest} task={task} act={act} />
        </>
      )}

      {inspecting && (
        <ProcessDialog
          title={`AI review, round ${index + 1}`}
          job={review}
          task={task}
          onClose={() => setInspecting(false)}
        />
      )}
    </>
  );
}

/**
 * The person's review, round by round, as the AI's is: what was submitted to them, and their
 * conversation with the agent about it. The open round has the box to reply, ask for changes or
 * approve.
 */
function YourReview({
  task,
  rounds,
  ai,
  latest,
  act,
}: {
  readonly task: Task;
  readonly rounds: readonly HumanRound[];
  readonly ai: readonly AiRound[];
  readonly latest: Job | undefined;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [index, setIndex] = useRound(rounds.length);
  const [reply, setReply] = useState('');
  const round = rounds[index];
  if (round === undefined) {
    return (
      <div className="v2-empty small">
        The work comes to you{' '}
        {task.aiReview ? 'once the AI approves it' : 'once the agent submits it'}.
      </div>
    );
  }
  const open =
    index === rounds.length - 1 && task.stage === 'human_review' && round.feedback === undefined;
  const answering = isLive(round.questions.at(-1));
  const summary = lastWords(round.submitted);
  const aiVerdict = [...ai]
    .reverse()
    .find(
      (candidate) =>
        candidate.review.approved === true && candidate.review.revision === round.revision,
    );
  const send = (kind: 'changes' | 'question') =>
    void act(async () => {
      await sendFeedback(task.id, reply, kind);
      setReply('');
    });

  return (
    <>
      <Rounds count={rounds.length} index={index} onIndex={setIndex} />
      <RevisionView task={task} number={round.revision} />
      <article className="v2-submitted">
        <header>
          <span className="v2-review-verdict">The agent’s summary</span>
          <span className="v2-muted">{time(round.submitted?.endedAt)}</span>
        </header>
        {summary !== null && <Markdown text={summary} />}
        {task.aiReview && aiVerdict !== undefined && (
          <p className="v2-submitted-ai">
            <span className="v2-dot done" /> AI review approved: {verdictOf(aiVerdict.review)}
          </p>
        )}
      </article>

      {round.questions.map((question, position) => (
        <div key={position} className="v2-chat">
          <div className="v2-bubble you">
            <div className="v2-bubble-who">You asked · {time(question.startedAt)}</div>
            <Markdown text={question.messages[0]?.content ?? ''} />
          </div>
          <WorkLog jobs={[question]} latest={latest} task={task} act={act} />
        </div>
      ))}

      {round.feedback !== undefined && (
        <div className="v2-chat">
          <div className="v2-bubble you changes">
            <div className="v2-bubble-who">
              You requested changes · {time(round.feedback.startedAt)}
            </div>
            <Markdown text={round.feedback.messages[0]?.content ?? ''} />
          </div>
          <WorkLog jobs={round.responses} latest={latest} task={task} act={act} />
        </div>
      )}

      {round.approved !== undefined && (
        <div className="v2-chat-divider done">
          ✓ You approved revision {round.revision} · {time(round.approved.startedAt)}
        </div>
      )}

      {open && !answering && (
        <div className="v2-composer attention">
          <div className="v2-composer-hint">
            Your turn: ask a question, request changes, or approve revision {round.revision}
          </div>
          <textarea
            rows={4}
            placeholder="Write a question or the changes you want… (Markdown)"
            value={reply}
            onChange={(event) => setReply(event.target.value)}
          />
          <div className="v2-composer-actions">
            <button
              disabled={!reply.trim()}
              onClick={() => send('question')}
              title="The agent answers without changing anything; the round stays open"
            >
              ? Ask
            </button>
            <button
              disabled={!reply.trim()}
              onClick={() => send('changes')}
              title="Closes this round: the agent makes a new revision"
            >
              ✎ Request changes
            </button>
            <span className="v2-spacer" />
            <button className="primary" onClick={() => void act(() => approve(task.id))}>
              ✓ Approve and publish
            </button>
          </div>
          <div className="v2-composer-note">
            A question keeps this round open and changes nothing. A change request closes it: the
            agent makes revision {(round.revision ?? 0) + 1}
            {task.aiReview ? ', which the AI reviews before it comes back to you' : ''}.
          </div>
        </div>
      )}
    </>
  );
}

/** Publishing: when it was, and the pull requests it opened, or why not yet. */
function Publish({
  task,
  jobs,
  act,
}: {
  readonly task: Task;
  readonly jobs: readonly Job[];
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const job = jobs.at(-1);
  if (task.stage === 'published' && job !== undefined) {
    return (
      <article className="v2-review approved">
        <header>
          <span className="v2-review-verdict">Published: out of draft</span>
          <span className="v2-muted">{time(job.endedAt)}</span>
        </header>
        <ul className="v2-prs">
          {task.repositories.map((repository) => (
            <li key={repository.name}>
              <span className="v2-repo">{repository.name}</span>
              {repository.pullRequestUrl && (
                <a href={repository.pullRequestUrl} target="_blank" rel="noreferrer">
                  {repository.title ?? 'Pull request'} ↗
                </a>
              )}
            </li>
          ))}
        </ul>
        <p className="v2-muted">
          The draft pull requests were marked ready for review. Merge them on GitHub.
        </p>
      </article>
    );
  }
  if (job !== undefined && isLive(job)) {
    return (
      <article className="v2-review running">
        <header>
          <span className="v2-review-verdict">Publishing…</span>
          <span className="v2-muted">{time(job.startedAt)}</span>
        </header>
        <p className="v2-live">Marking the draft pull requests ready for review…</p>
      </article>
    );
  }
  if (job?.state === 'failed') {
    return (
      <article className="v2-review failed">
        <header>
          <span className="v2-review-verdict">Publishing failed</span>
          <span className="v2-muted">{time(job.endedAt)}</span>
        </header>
        <p className="v2-error">{job.error}</p>
        <footer>
          <button className="primary" onClick={() => void act(() => retry(task.id))}>
            ↻ Try again
          </button>
        </footer>
      </article>
    );
  }
  return (
    <div className="v2-empty small">
      Not published yet: the pull requests are drafts.{' '}
      {task.humanReview
        ? 'It’s published once you approve it.'
        : 'It’s published once the reviews pass.'}
    </div>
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
    return <Markdown className="v2-prompt" text={message.content ?? ''} />;
  }
  return (
    <>
      {message.content && <Markdown className="v2-said" text={message.content} />}
      {message.tool_calls?.map((call) =>
        call.function.name === 'push' || call.function.name === 'wait_for_checks' ? (
          <EventView key={call.id} call={call} result={results.get(call.id)} />
        ) : (
          <ToolView key={call.id} call={call} result={results.get(call.id)} />
        ),
      )}
    </>
  );
}

/**
 * A push, or a wait for CI, as an event on the timeline rather than a tool call: the pull request
 * opened or updated, the commit, and how CI went.
 */
function EventView({
  call,
  result,
}: {
  readonly call: ToolCall;
  readonly result: string | undefined;
}) {
  let repository = '';
  try {
    repository = (JSON.parse(call.function.arguments) as { repository?: string }).repository ?? '';
  } catch {
    // As it came
  }
  if (call.function.name === 'push') {
    const sha = /Pushed (\w+)/.exec(result ?? '')?.[1];
    const opened = /Opened draft pull request #(\d+)/.exec(result ?? '')?.[1];
    const updated = /draft pull request #(\d+) updated/.exec(result ?? '')?.[1];
    const number = opened ?? updated;
    return (
      <div className={`v2-event ${result === undefined ? 'running' : opened ? 'opened' : 'push'}`}>
        <span className="v2-event-icon">{opened ? '⇡' : '↑'}</span>
        <span>
          {result === undefined ? (
            <>
              Pushing to <strong>{shortName(repository)}</strong>…
            </>
          ) : (
            <>
              {opened ? 'Opened draft PR ' : 'Pushed to '}
              <a
                href={`https://github.com/${repository}/pull/${number}`}
                target="_blank"
                rel="noreferrer"
              >
                {shortName(repository)} #{number}
              </a>
            </>
          )}
        </span>
        {sha && <code className="v2-sha">{sha}</code>}
      </div>
    );
  }
  const passed = result?.startsWith('CI passed');
  const failure = result?.split('\n\n')[1];
  return (
    <div
      className={`v2-event ci ${result === undefined ? 'running' : passed ? 'passed' : 'failed'}`}
    >
      <span className="v2-event-icon">
        {result === undefined ? <span className="v2-spinner" /> : passed ? '✓' : '✗'}
      </span>
      <span>
        CI {result === undefined ? 'running' : passed ? 'passed' : 'failed'} on{' '}
        <strong>{shortName(repository)}</strong>
        {failure && <code className="v2-event-detail">{failure}</code>}
      </span>
    </div>
  );
}

/**
 * A revision: what a review round looks at, one row per repository, with its pull request, the
 * commit, how CI went, and what changed since the revision before.
 */
function RevisionView({
  task,
  number,
}: {
  readonly task: Task;
  readonly number: number | null | undefined;
}) {
  const revision = task.revisions?.find((candidate) => candidate.number === number);
  if (revision === undefined) {
    return null;
  }
  return (
    <div className="v2-revision">
      <div className="v2-revision-head">
        <span>
          Reviewed state · <strong>revision {revision.number}</strong>
        </span>
        <span className="v2-muted">{time(revision.createdAt)}</span>
      </div>
      <table>
        <tbody>
          {revision.repositories.map((repository) => (
            <tr key={repository.name}>
              <td className="v2-revision-repo">{shortName(repository.name)}</td>
              <td>
                <a href={repository.url} target="_blank" rel="noreferrer">
                  #{repository.number}
                </a>
              </td>
              <td>
                <a
                  href={`${repository.url}/commits/${repository.sha}`}
                  target="_blank"
                  rel="noreferrer"
                >
                  <code className="v2-sha">{repository.sha.slice(0, 7)}</code>
                </a>
              </td>
              <td>
                <span className={`v2-ci ${repository.checks}`}>
                  {repository.checks === 'passed'
                    ? '✓ CI'
                    : repository.checks === 'failed'
                      ? '✗ CI'
                      : '… CI'}
                </span>
              </td>
              <td className="v2-revision-diff">
                {repository.previousSha === null ? (
                  <a href={`${repository.url}/files`} target="_blank" rel="noreferrer">
                    Full diff ↗
                  </a>
                ) : repository.previousSha === repository.sha ? (
                  <span className="v2-muted">unchanged</span>
                ) : (
                  <a
                    href={`https://github.com/${repository.name}/compare/${repository.previousSha}...${repository.sha}`}
                    target="_blank"
                    rel="noreferrer"
                  >
                    Δ since rev. {revision.number - 1} ↗
                  </a>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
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
