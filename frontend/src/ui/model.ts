import type { CycleState, Job, JobState, Stage, Task } from '../api.ts';

/**
 * Where a task stands for the person, which is what the board groups by: whether it needs them,
 * is moving on its own, is blocked on other tasks, is still a plan, or is done.
 */
export type Lane = 'attention' | 'moving' | 'blocked' | 'planned' | 'done';

export const lanes: readonly {
  readonly id: Lane;
  readonly label: string;
  readonly hint: string;
}[] = [
  { id: 'attention', label: 'Needs you', hint: 'Reviews and failures' },
  { id: 'moving', label: 'In progress', hint: 'Agents and AI reviewers at work' },
  { id: 'blocked', label: 'Blocked', hint: 'Waiting for tasks they depend on' },
  { id: 'planned', label: 'Planned', hint: 'Drafts, not started' },
  { id: 'done', label: 'Published', hint: 'Pull requests opened' },
];

/** The board's columns, in the order a task moves through them. */
export type Column = 'planned' | 'progress' | 'reviewing' | 'published';

export const columns: readonly {
  readonly id: Column;
  readonly label: string;
  readonly hint: string;
}[] = [
  { id: 'planned', label: 'Planned', hint: 'Drafts and waiting tasks' },
  {
    id: 'progress',
    label: 'In progress',
    hint: 'Implementing, drafts, CI',
  },
  { id: 'reviewing', label: 'In review', hint: 'Your review and the AI’s' },
  { id: 'published', label: 'Published', hint: 'Pull requests ready' },
];

export function columnOf(stage: Stage): Column {
  switch (stage) {
    case 'draft':
    case 'waiting':
      return 'planned';
    case 'work':
      return 'progress';
    case 'ai_review':
    case 'human_review':
      return 'reviewing';
    default:
      return 'published';
  }
}

/** Why a task needs the person. */
export type Ask = 'review' | 'failed' | 'stopped' | 'unfinished';

export type Status = {
  readonly lane: Lane;
  readonly label: string;
  readonly tone: 'attention' | 'running' | 'idle' | 'done' | 'failed' | 'draft';
  readonly ask?: Ask;
};

const running = (state: JobState | null | undefined) => state === 'queued' || state === 'running';

const movingLabels: Partial<Record<Stage, string>> = {
  human_review: 'Answering your question',
  work: 'Agent working',
  ai_review: 'AI reviewing',
  publish: 'Publishing',
};

export function statusOf(
  stage: Stage,
  state: JobState | null | undefined,
  cycle: CycleState,
): Status {
  if (stage === 'published') {
    return { lane: 'done', label: 'Published', tone: 'done' };
  }
  if (stage === 'draft') {
    return cycle === 'past'
      ? { lane: 'attention', label: 'Unfinished', tone: 'idle', ask: 'unfinished' }
      : { lane: 'planned', label: 'Draft', tone: 'draft' };
  }
  if (stage === 'waiting') {
    return { lane: 'blocked', label: 'Blocked', tone: 'idle' };
  }
  if (running(state)) {
    return { lane: 'moving', label: movingLabels[stage] ?? 'Running', tone: 'running' };
  }
  if (state === 'failed') {
    return { lane: 'attention', label: 'Failed', tone: 'failed', ask: 'failed' };
  }
  if (state === 'cancelled') {
    return { lane: 'attention', label: 'Stopped', tone: 'attention', ask: 'stopped' };
  }
  if (stage === 'human_review') {
    return { lane: 'attention', label: 'Ready for review', tone: 'attention', ask: 'review' };
  }
  return { lane: 'moving', label: movingLabels[stage] ?? 'Queued', tone: 'running' };
}

export const taskStatus = (task: Task, cycle: CycleState) =>
  statusOf(task.stage, task.jobs.at(-1)?.state, cycle);

/** The steps a task goes through, given the reviews it asked for. */
export function pipelineOf(
  task: Pick<Task, 'aiReview' | 'humanReview'>,
): readonly { readonly stage: Stage; readonly label: string }[] {
  return [
    { stage: 'work', label: 'Agent' },
    ...(task.aiReview ? [{ stage: 'ai_review' as const, label: 'AI review' }] : []),
    ...(task.humanReview ? [{ stage: 'human_review' as const, label: 'Your review' }] : []),
    { stage: 'publish', label: 'Publish' },
  ];
}

const stageOrder: readonly Stage[] = [
  'draft',
  'waiting',
  'work',
  'ai_review',
  'human_review',
  'publish',
  'published',
];
export const stageIndex = (stage: Stage) => stageOrder.indexOf(stage);

/** The last thing the agent said in a job, e.g. its summary. */
export function lastWords(job: Job | undefined): string | null {
  const said = job?.messages.filter((message) => message.role === 'assistant' && message.content);
  return said?.at(-1)?.content ?? null;
}

/** What a review concluded, in the reviewer's words. */
export function verdictOf(job: Job): string | null {
  for (const message of job.messages) {
    for (const call of message.tool_calls ?? []) {
      if (call.function.name === 'verdict') {
        try {
          const args = JSON.parse(call.function.arguments) as {
            approved?: boolean;
            feedback?: string;
          };
          return args.feedback ?? (args.approved === true ? 'Approved' : null);
        } catch {
          return call.function.arguments;
        }
      }
      if (call.function.name === 'approve' || call.function.name === 'request_changes') {
        try {
          const args = JSON.parse(call.function.arguments) as {
            summary?: string;
            feedback?: string;
          };
          return args.summary ?? args.feedback ?? null;
        } catch {
          return call.function.arguments;
        }
      }
    }
  }
  return null;
}

/** A repository's short name, without its owner. */
export const shortName = (repository: string) => repository.split('/')[1] ?? repository;

export const cycleStateLabels: Record<CycleState, string> = {
  past: 'Past',
  editing: 'Planning',
  running: 'Running',
  done: 'Done',
  draft: 'Draft',
};
