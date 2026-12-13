import { type Cycle, type CycleState, type JobState, type Stage, isEditable } from '../api.ts';

/** The board's columns, in the order a task moves through them. */
export type Column = 'planned' | 'progress' | 'reviewing' | 'published';

export const columns: readonly {
  readonly id: Column;
  readonly label: string;
  readonly hint: string;
}[] = [
  { id: 'planned', label: 'Planned', hint: 'Drafts and waiting tasks' },
  { id: 'progress', label: 'In progress', hint: 'Agents at work' },
  { id: 'reviewing', label: 'In review', hint: 'Your review and the AI’s' },
  { id: 'published', label: 'Published', hint: 'Pull requests opened' },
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
    case 'publish':
    case 'published':
      return 'published';
  }
}

/** Why a task needs the person. */
export type Ask = 'review' | 'failed' | 'stopped' | 'idle' | 'unfinished';

/** What a status's dot and label look like. */
export type Tone = 'attention' | 'running' | 'idle' | 'done' | 'failed' | 'draft';

/** How a task stands for the person: its label, its tone, and why it needs them, if it does. */
export type Status = {
  readonly label: string;
  readonly tone: Tone;
  readonly ask?: Ask;
};

const workingLabels: Partial<Record<Stage, string>> = {
  work: 'Agent working',
  ai_review: 'AI reviewing',
  publish: 'Publishing',
};

/** How a task at [stage], whose latest job is in [state], of a cycle in [cycle], stands. */
export function statusOf(
  stage: Stage,
  state: JobState | null | undefined,
  cycle: CycleState,
): Status {
  switch (stage) {
    case 'published':
      return { label: 'Published', tone: 'done' };
    case 'draft':
      return cycle === 'past'
        ? { label: 'Unfinished', tone: 'idle', ask: 'unfinished' }
        : { label: 'Draft', tone: 'draft' };
    case 'waiting':
      return { label: 'Blocked', tone: 'idle' };
    default:
  }
  if (state === 'queued' || state === 'running') {
    return { label: workingLabels[stage] ?? 'Running', tone: 'running' };
  }
  if (state === 'failed') {
    return { label: 'Failed', tone: 'failed', ask: 'failed' };
  }
  if (state === 'cancelled') {
    return { label: 'Stopped', tone: 'attention', ask: 'stopped' };
  }
  if (stage === 'human_review') {
    return { label: 'Ready for review', tone: 'attention', ask: 'review' };
  }
  if (stage === 'work' && state === 'done') {
    // The agent ended without submitting, and waits for feedback
    return { label: 'Ended without submitting', tone: 'attention', ask: 'idle' };
  }
  return { label: 'Queued', tone: 'running' };
}

/** Whether a task with [status] is moving on its own, a job of its running. */
export const isMoving = (status: Status) => status.tone === 'running';

export const cycleStateLabels: Record<CycleState, string> = {
  past: 'Past',
  editing: 'Planning',
  running: 'Running',
  done: 'Done',
  draft: 'Draft',
};

/**
 * Why the tasks of [cycle] can't be acted on now (approved, sent feedback, tried again), or null
 * when they can: only while the cycle runs, or is done, which runs it again.
 */
export function lockReason(cycle: Pick<Cycle, 'state'>): string | null {
  switch (cycle.state) {
    case 'running':
    case 'done':
      return null;
    case 'editing':
      return 'The cycle is stopped. Run it to carry on.';
    case 'draft':
      return 'This cycle hasn’t started.';
    case 'past':
      return 'This cycle is over.';
  }
}

/** Why the definition of a task at [stage] of [cycle] can't change now, or null when it can. */
export function frozenReason(stage: Stage, cycle: Pick<Cycle, 'state'>): string | null {
  if (cycle.state === 'past') {
    return 'This cycle is over.';
  }
  if (stage === 'draft') {
    return isEditable(cycle.state)
      ? null
      : 'Locked while the cycle runs. Stop the cycle to edit tasks that haven’t started.';
  }
  if (stage === 'waiting') {
    return 'Locked while the cycle runs. Stop the cycle to change it before it starts.';
  }
  return 'Frozen: the agent started from this definition. To change course, give it feedback.';
}

/** A repository's short name, without its owner. */
export const shortName = (repository: string) => repository.split('/')[1] ?? repository;
