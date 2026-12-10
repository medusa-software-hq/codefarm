import { type CycleState, type JobState, type Stage, isRunning } from './api.ts';

/** What a task is doing, while a job of its stage runs. */
const runningLabels: Record<Stage, string> = {
  draft: 'Draft',
  waiting: 'Waiting for its dependencies',
  work: 'Working',
  ai_review: 'AI review',
  human_review: 'Your review',
  publish: 'Publishing',
  published: 'Published',
};

/** What a task waits for, once its stage's job is done, or as it waits for the person. */
const idleLabels: Record<Stage, string> = {
  draft: 'Draft',
  waiting: 'Waiting for its dependencies',
  work: 'Waiting for feedback',
  ai_review: 'AI review',
  human_review: 'Your review',
  publish: 'Publishing',
  published: 'Published',
};

/** How a task stands: its label, and the class of the dot that shows it. */
function status(
  stage: Stage,
  state: JobState | null | undefined,
): { readonly label: string; readonly tone: string } {
  if (stage === 'draft') {
    return { label: 'Draft', tone: 'draft' };
  }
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

/** How a task of a cycle in [cycle] stands: a draft left in a past cycle is unfinished. */
export const taskStatus = (
  stage: Stage,
  state: JobState | null | undefined,
  cycle: CycleState,
): { readonly label: string; readonly tone: string } =>
  cycle === 'past' && stage === 'draft'
    ? { label: 'Unfinished', tone: 'stopped' }
    : status(stage, state);
