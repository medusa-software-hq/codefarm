import type {
  ApiKey,
  Revision,
  Cycle,
  CycleState,
  CycleSummary,
  Job,
  JobState,
  Message,
  Repository,
  Stage,
  Task,
  TaskForm,
  TaskLink,
} from '../api.ts';
import type { JobTrigger } from '../api.ts';
import {
  type Beat,
  type Effect,
  publishScript,
  questionScript,
  reviewScript,
  startingMessage,
  workScript,
} from './script.ts';

/**
 * A fake of Codefarm's service, in the browser: the person's cycles and tasks, the listed
 * repositories and API keys, with jobs that play out a script over time in place of the worker.
 * Kept in localStorage, so a reload keeps what was done; `reset()` starts over from the samples.
 */

type MockJob = {
  kind: Job['kind'];
  state: JobState;
  partial: string | null;
  step: string | null;
  error: string | null;
  approved: boolean | null;
  comment?: string;
  messages: Message[];
  /** What's left to play, and how far into its first beat it is. */
  script: Beat[];
  elapsed: number;
  trigger: JobTrigger;
  revision: number | null;
  produced: number | null;
  startedAt: string;
  endedAt: string | null;
  /** Whether it fails once its script is played, to show a failure. */
  fails?: string;
};

/** A task's repository, as the fake changes it. */
type MockRepository = { -readonly [K in keyof Repository]: Repository[K] };

type MockTask = {
  id: string;
  cycle: string;
  title: string;
  description: string;
  branch: string;
  aiReview: boolean;
  humanReview: boolean;
  stage: Stage;
  repositories: MockRepository[];
  dependsOn: string[];
  jobs: MockJob[];
  /** Whether its next AI review asks for changes, to show that path. */
  picky?: boolean;
  /** Whether CI fails once on its next agent run, to show that path. */
  flakyCi?: boolean;
  revisions: Revision[];
};

type MockCycle = { id: string; number: number; state: CycleState; tasks: string[] };

type State = {
  cycles: MockCycle[];
  tasks: Record<string, MockTask>;
  repositories: string[];
  apiKeys: ApiKey[];
};

/** An answer the service would give: a value, or an error with its status. */
export type Result<T> = { ok: true; value: T } | { ok: false; status: number; error: string };

const ok = <T>(value: T): Result<T> => ({ ok: true, value });
const fail = (status: number, error: string): Result<never> => ({ ok: false, status, error });

const storageKey = 'codefarm-mock-v7';

/** How fast fake jobs play: a beat's tick, and how many characters the agent writes in one. */
export const tickMs = 600;
const charsPerTick = 24;

const id = () => crypto.randomUUID();

const titleLength = 60;
const maxRepositories = 5;

const slug = (title: string) =>
  title
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '')
    .slice(0, 40);

// --- Jobs -----------------------------------------------------------------------------------------

/**
 * The fake's clock: real time, except while the samples are built, when it's set back a few hours
 * and moves on with every beat, so their history has times that read as such.
 */
let replaying: number | null = null;
const now = () => new Date(replaying ?? Date.now()).toISOString();

function newJob(
  kind: Job['kind'],
  start: string | null,
  script: Beat[],
  trigger: JobTrigger,
): MockJob {
  return {
    trigger,
    revision: null,
    produced: null,
    startedAt: now(),
    endedAt: null,

    kind,
    state: 'queued',
    partial: null,
    step: null,
    error: null,
    approved: null,
    messages: start === null ? [] : [startingMessage(start)],
    script,
    elapsed: 0,
  };
}

/** Plays a job's script one tick on; answers whether it has ended. */
function advance(job: MockJob, task?: MockTask): boolean {
  if (replaying !== null) {
    replaying += 9000;
  }
  if (job.state === 'queued') {
    job.state = 'running';
    return false;
  }
  if (job.state !== 'running') {
    return true;
  }

  const beat = job.script[0];
  if (beat === undefined) {
    job.step = null;
    job.partial = null;
    if (job.fails !== undefined) {
      job.state = 'failed';
      job.error = job.fails;
    } else {
      job.state = 'done';
    }
    job.endedAt = now();
    return true;
  }

  job.elapsed += 1;
  switch (beat.kind) {
    case 'step':
      job.step = beat.text;
      if (job.elapsed >= beat.ticks) {
        next(job);
      }
      break;
    case 'say': {
      job.step = null;
      const written = job.elapsed * charsPerTick;
      if (written < beat.content.length) {
        job.partial = beat.content.slice(0, written);
      } else {
        job.partial = null;
        job.messages.push({
          role: 'assistant',
          content: beat.content,
          ...(beat.calls === undefined ? {} : { tool_calls: beat.calls }),
        });
        for (const call of beat.calls ?? []) {
          if (call.function.name === 'approve') {
            job.approved = true;
          }
          if (call.function.name === 'request_changes') {
            job.approved = false;
          }
        }
        next(job);
      }
      break;
    }
    case 'answer':
      if (job.elapsed >= beat.ticks) {
        const content =
          beat.effect !== undefined && task !== undefined
            ? applyEffect(task, beat.effect)
            : beat.content;
        job.messages.push({ role: 'tool', tool_call_id: beat.id, content });
        next(job);
      }
      break;
  }
  return false;
}

function next(job: MockJob) {
  job.script.shift();
  job.elapsed = 0;
}

/** Plays a job to its end at once, for the samples' history. */
const hex = () =>
  Array.from(crypto.getRandomValues(new Uint8Array(20)), (byte) =>
    byte.toString(16).padStart(2, '0'),
  ).join('');

let pullRequestCount = 140;

/** Pushes to a repository's branch, or runs its CI, as a tool of the agent's does; answers what happened. */
function applyEffect(task: MockTask, effect: Effect): string {
  const repository = task.repositories.find(({ name }) => name === effect.repository);
  if (repository === undefined) {
    return 'There is no such repository.';
  }
  if (effect.kind === 'push') {
    repository.headSha = hex();
    repository.checks = 'running';
    const short = repository.headSha.slice(0, 7);
    if (repository.number == null) {
      repository.number = pullRequestCount += 1;
      repository.pullRequestUrl = `https://github.com/${repository.name}/pull/${repository.number}`;
      repository.draft = true;
      repository.title = task.title;
      return `Pushed ${short} to ${task.branch}. Opened draft pull request #${repository.number}; CI started.`;
    }
    return `Pushed ${short} to ${task.branch}; draft pull request #${repository.number} updated. CI started.`;
  }
  repository.checks = effect.passed ? 'passed' : 'failed';
  return effect.passed
    ? 'CI passed: build ✓ test ✓ lint ✓'
    : `CI failed: build ✓ test ✓ lint ✗\n\n${effect.failure ?? ''}`;
}

/** Records the repositories' heads as the task's next revision, once its agent's work is done. */
function snapshot(task: MockTask): number {
  const previous = task.revisions.at(-1);
  const number = task.revisions.length + 1;
  task.revisions.push({
    number,
    createdAt: now(),
    repositories: task.repositories.flatMap((repository) =>
      repository.number == null || repository.headSha == null
        ? []
        : [
            {
              name: repository.name,
              number: repository.number,
              url: repository.pullRequestUrl!,
              sha: repository.headSha,
              checks: repository.checks ?? 'passed',
              previousSha:
                previous?.repositories.find(({ name }) => name === repository.name)?.sha ?? null,
            },
          ],
    ),
  });
  return number;
}

const latestRevision = (task: MockTask) => task.revisions.at(-1)?.number ?? null;

function finish(job: MockJob, task?: MockTask): MockJob {
  while (!advance(job, task)) {
    // Played
  }
  return job;
}

// --- Tasks moving on ------------------------------------------------------------------------------

const latest = (task: MockTask) => task.jobs.at(-1);
const isBusy = (task: MockTask) => {
  const state = latest(task)?.state;
  return state === 'queued' || state === 'running';
};
const repoNames = (task: MockTask) => task.repositories.map(({ name }) => name);

function startWork(task: MockTask, start: string, trigger: JobTrigger = 'start') {
  task.stage = 'work';
  const ciFailsOnce = task.flakyCi === true;
  task.flakyCi = false;
  const job = newJob(
    'work',
    start,
    workScript(task.title, repoNames(task), { ciFailsOnce }),
    trigger,
  );
  job.revision = latestRevision(task);
  task.jobs.push(job);
}

/** Has the agent answer the person's question about the revision under review, changing nothing. */
function startQuestion(task: MockTask, question: string) {
  const revision = latestRevision(task) ?? 1;
  const job = newJob('work', question, questionScript(question, revision), 'question');
  job.revision = revision;
  task.jobs.push(job);
}

function startReview(task: MockTask) {
  task.stage = 'ai_review';
  const approved = !task.picky;
  task.picky = false;
  task.jobs.push(
    newJob(
      'review',
      `Review the work submitted on "${task.title}".`,
      reviewScript(repoNames(task), approved),
      'submitted',
    ),
  );
  task.jobs.at(-1)!.revision = latestRevision(task);
}

function startPublish(task: MockTask, trigger: JobTrigger = 'submitted') {
  task.stage = 'publish';
  const job = newJob('publish', null, publishScript(), trigger);
  job.revision = latestRevision(task);
  task.jobs.push(job);
}

/** What comes after a review by the person, or none. */
function afterReviews(task: MockTask, aiDone: boolean) {
  if (task.aiReview && !aiDone) {
    startReview(task);
  } else if (task.humanReview) {
    task.stage = 'human_review';
  } else {
    startPublish(task);
  }
}

/** Moves a task on once its latest job is done. */
function onDone(state: State, task: MockTask, job: MockJob) {
  if (job.state !== 'done') {
    return;
  }
  switch (job.kind) {
    case 'work':
      if (job.trigger === 'question') {
        task.stage = 'human_review';
        return;
      }
      for (const repository of task.repositories) {
        repository.title = task.title;
        repository.description = `${task.title}.\n\nThe tests cover the new case.`;
      }
      job.produced = snapshot(task);
      // AI review is a phase before yours: once you have reviewed, the work comes back to you
      afterReviews(
        task,
        task.jobs.some(
          (candidate) => candidate.kind === 'work' && candidate.trigger === 'human_review',
        ),
      );
      break;
    case 'review':
      if (job.approved === false) {
        const feedback = job.messages
          .flatMap((message) => message.tool_calls ?? [])
          .find((call) => call.function.name === 'request_changes');
        const args = JSON.parse(feedback?.function.arguments ?? '{}') as { feedback?: string };
        startWork(task, args.feedback ?? '', 'ai_review');
      } else {
        afterReviews(task, true);
      }
      break;
    case 'publish':
      task.stage = 'published';
      for (const repository of task.repositories) {
        repository.draft = false;
      }
      task.repositories.forEach((repository, index) => {
        repository.pullRequestUrl ??= `https://github.com/${repository.name}/pull/${100 + index + task.title.length}`;
      });
      startReady(state, cycleOf(state, task));
      break;
  }
}

const cycleOf = (state: State, task: MockTask) =>
  state.cycles.find(({ id: cycle }) => cycle === task.cycle)!;

/** Starts the running cycle's waiting tasks whose dependencies are all published, or ends it. */
function startReady(state: State, cycle: MockCycle) {
  if (cycle.state !== 'running') {
    return;
  }
  const tasks = cycle.tasks.map((task) => state.tasks[task]!);
  for (const task of tasks) {
    if (
      task.stage === 'waiting' &&
      task.dependsOn.every((dependency) => state.tasks[dependency]?.stage === 'published')
    ) {
      startWork(task, task.description);
    }
  }
  if (tasks.length > 0 && tasks.every((task) => task.stage === 'published')) {
    cycle.state = 'done';
  }
}

/** Plays every running job one tick on; answers whether anything changed. */
function tick(state: State): boolean {
  let changed = false;
  for (const task of Object.values(state.tasks)) {
    const job = latest(task);
    if (job === undefined || (job.state !== 'queued' && job.state !== 'running')) {
      continue;
    }
    changed = true;
    if (advance(job, task)) {
      onDone(state, task, job);
    }
  }
  return changed;
}

// --- Samples --------------------------------------------------------------------------------------

function sampleTask(
  cycle: MockCycle,
  title: string,
  description: string,
  repositories: string[],
  options: { aiReview?: boolean; humanReview?: boolean; dependsOn?: MockTask[] } = {},
): MockTask {
  const task: MockTask = {
    id: id(),
    cycle: cycle.id,
    title,
    description,
    branch: `codefarm/${slug(title)}`,
    aiReview: options.aiReview ?? false,
    humanReview: options.humanReview ?? true,
    stage: 'draft',
    repositories: repositories.map((name) => ({ name })),
    dependsOn: (options.dependsOn ?? []).map(({ id: dependency }) => dependency),
    jobs: [],
    revisions: [],
  };
  cycle.tasks.push(task.id);
  return task;
}

/** Plays a task's jobs at once until it reaches [stage], then [ticks] of the job it's at. */
function playTo(state: State, task: MockTask, stage: Stage, ticks = 0) {
  startWork(task, task.description);
  playOn(state, task, stage, ticks);
}

/** Plays a task's jobs on from where it is, as [playTo] does. */
function playOn(state: State, task: MockTask, stage: Stage, ticks = 0) {
  while (task.stage !== stage) {
    const job = latest(task)!;
    if (task.stage === 'human_review') {
      startPublish(task, 'approved');
      continue;
    }
    finish(job, task);
    onDone(state, task, job);
  }
  const job = latest(task);
  for (let index = 0; index < ticks && job !== undefined; index += 1) {
    advance(job, task);
  }
}

function samples(): State {
  replaying = Date.now() - 5 * 60 * 60 * 1000;
  const state: State = {
    cycles: [],
    tasks: {},
    repositories: ['acme/web', 'acme/api', 'acme/infra', 'acme/design-system'],
    apiKeys: [
      {
        id: id(),
        name: 'CI release bot',
        prefix: 'cf_8Kq2',
        createdAt: '2026-11-02T09:14:00Z',
        lastUsedAt: '2026-12-10T17:42:00Z',
      },
      {
        id: id(),
        name: 'Laptop script',
        prefix: 'cf_Zr7m',
        createdAt: '2026-12-01T12:00:00Z',
        lastUsedAt: null,
      },
    ],
  };
  const add = (task: MockTask) => {
    state.tasks[task.id] = task;
    return task;
  };

  // A past cycle, all published but one left unfinished
  const past: MockCycle = { id: id(), number: 1, state: 'past', tasks: [] };
  state.cycles.push(past);
  for (const [title, repositories] of [
    ['Add a dark theme toggle', ['acme/web']],
    ['Paginate the orders endpoint', ['acme/api']],
    ['Move staging to the new cluster', ['acme/infra']],
  ] as const) {
    const task = add(sampleTask(past, title, `${title}.`, [...repositories]));
    playTo(state, task, 'published');
  }
  const unfinished = add(
    sampleTask(past, 'Try a GraphQL gateway', 'Spike a GraphQL gateway in front of the API.', [
      'acme/api',
    ]),
  );
  playTo(state, unfinished, 'human_review');

  // The current cycle, running, with a task at each stage
  // Built while editing, so it isn't found done before its tasks are added; runs once they are
  const current: MockCycle = { id: id(), number: 2, state: 'editing', tasks: [] };
  state.cycles.push(current);
  const tokens = add(
    sampleTask(
      current,
      'Add design tokens for spacing',
      'Add spacing tokens (4, 8, 12, 16, 24, 32) to the design system and export them.',
      ['acme/design-system'],
    ),
  );
  playTo(state, tokens, 'published');
  const settings = add(
    sampleTask(
      current,
      'Redesign the settings page',
      [
        'Rebuild the settings page with the new spacing tokens.',
        '',
        '## Why',
        '',
        'The settings page grew one field at a time and reads as a single long form. People miss the notification settings entirely, and saving the whole page at once means one invalid field blocks every other change.',
        '',
        '## What to do',
        '',
        '1. Group the fields into sections: **Profile**, **Notifications**, **Security** and **Billing**, each a card with its own heading.',
        '2. Give each section its own *Save* button, enabled only once something in it changed.',
        '3. Use the spacing tokens from `@acme/design-system` (`space.4` between fields, `space.8` between sections) instead of the hard-coded pixel values.',
        '4. Keep the URL anchors (`/settings#billing`) working: the billing emails link to them.',
        '',
        '## Out of scope',
        '',
        '- The avatar upload: it stays as it is.',
        '- Any change to the settings API.',
        '',
        '## Done when',
        '',
        '- [ ] Each section saves on its own, and a failing one shows its error inline',
        '- [ ] No hard-coded spacing is left in `src/settings/`',
        '- [ ] The existing settings tests pass, and there is one per section for saving',
        '',
        '```ts',
        "import { space } from '@acme/design-system';",
        '',
        'const Section = styled.section`',
        '  padding: ${space[8]};',
        '`;',
        '```',
      ].join('\n'),
      ['acme/web', 'acme/design-system'],
      { aiReview: true, dependsOn: [tokens] },
    ),
  );
  settings.flakyCi = true;
  playTo(state, settings, 'human_review');
  // A round of the person's review: a question first, then a change, which went through the AI again
  startQuestion(settings, 'Is there a test for each section saving on its own?');
  finish(latest(settings)!, settings);
  onDone(state, settings, latest(settings)!);
  startWork(
    settings,
    'Looks good overall. Two things:\n\n- Headings in **sentence case** (\u201cNotification settings\u201d, not \u201cNotification Settings\u201d).\n- The Billing section should stay collapsed by default: most people never open it.',
    'human_review',
  );
  playOn(state, settings, 'human_review');
  const export_ = add(
    sampleTask(
      current,
      'Export invoices as CSV',
      [
        'Add a CSV export of invoices.',
        '',
        '## API (`acme/api`)',
        '',
        '- `GET /invoices/export?from=YYYY-MM-DD&to=YYYY-MM-DD` answers `text/csv`, streamed, with a header row.',
        '- Columns: `number`, `issued_at`, `customer`, `net`, `vat`, `gross`, `currency`, `status`.',
        '- At most 366 days per export; answer `400` with a message past that.',
        '',
        '## UI (`acme/web`)',
        '',
        '- An **Export** button on the invoices page opens a date range picker, defaulting to the last full month.',
        '- The download starts right away; show a toast if the API refuses the range.',
        '',
        '| Field | Format |',
        '| --- | --- |',
        '| `issued_at` | ISO 8601, UTC |',
        '| amounts | decimal with a dot, no thousands separator |',
      ].join('\n'),
      ['acme/api', 'acme/web'],
      { aiReview: true },
    ),
  );
  export_.picky = true;
  export_.flakyCi = true;
  playTo(state, export_, 'ai_review');
  // Its first AI review asks for changes, which the agent is working on
  playOn(state, export_, 'work', 12);
  const rateLimit = add(
    sampleTask(
      current,
      'Rate-limit the login endpoint',
      'Limit login attempts to 5 a minute per IP, answering 429 past that.',
      ['acme/api'],
      { humanReview: false },
    ),
  );
  startWork(rateLimit, rateLimit.description);
  const failed = latest(rateLimit)!;
  failed.fails = 'The sandbox ran out of memory running the tests.';
  failed.script = failed.script.slice(0, 6);
  finish(failed, rateLimit);
  add(
    sampleTask(
      current,
      'Show invoice exports on the dashboard',
      'List the latest invoice exports on the dashboard, with a link to download each.',
      ['acme/web'],
      { dependsOn: [export_] },
    ),
  ).stage = 'waiting';
  add(
    sampleTask(
      current,
      'Document the settings API',
      'Document the settings endpoints the new page uses.',
      ['acme/api'],
      { dependsOn: [settings] },
    ),
  ).stage = 'waiting';

  current.state = 'running';

  const passkeys = add(
    sampleTask(
      current,
      'Let people sign in with passkeys',
      [
        'Add passkeys as a way to sign in, next to passwords.',
        '',
        'Use WebAuthn through `@simplewebauthn/server` in the API and `@simplewebauthn/browser` in the web app.',
        '',
        '- Registering a passkey lives under **Settings → Security**.',
        '- The sign-in page offers *Sign in with a passkey* above the password form, with conditional UI where the browser supports it.',
        '- Keep passwords working; nobody is forced onto passkeys.',
      ].join('\n'),
      ['acme/api', 'acme/web'],
      { aiReview: true },
    ),
  );
  // Its agent is at work, alongside the CSV export's
  startWork(passkeys, passkeys.description);

  // A draft of the next cycle
  const draft: MockCycle = { id: id(), number: 3, state: 'draft', tasks: [] };
  state.cycles.push(draft);
  const audit = add(
    sampleTask(draft, 'Audit color contrast', 'Find and fix text below WCAG AA contrast.', [
      'acme/web',
      'acme/design-system',
    ]),
  );
  add(
    sampleTask(
      draft,
      'Add a high-contrast theme',
      'Add a high-contrast theme to the design system, built on the audit.',
      ['acme/design-system'],
      { aiReview: true, dependsOn: [audit] },
    ),
  );

  replaying = null;
  return state;
}

// --- Keeping it ----------------------------------------------------------------------------------

function load(): State {
  try {
    const kept = localStorage.getItem(storageKey);
    if (kept !== null) {
      return JSON.parse(kept) as State;
    }
  } catch {
    // Starts over
  }
  return samples();
}

let state = load();
const save = () => localStorage.setItem(storageKey, JSON.stringify(state));

/** Starts over from the samples. */
export function reset() {
  state = samples();
  save();
}

setInterval(() => {
  if (tick(state)) {
    save();
  }
}, tickMs);

// --- Answers --------------------------------------------------------------------------------------

const link = (task: MockTask): TaskLink => ({ id: task.id, title: task.title, stage: task.stage });

const jobOf = (job: MockJob): Job => ({
  kind: job.kind,
  state: job.state,
  partial: job.partial,
  step: job.step,
  error: job.error,
  approved: job.approved,
  messages: job.messages,
  trigger: job.trigger,
  startedAt: job.startedAt,
  endedAt: job.endedAt,
  revision: job.revision,
  produced: job.produced,
  ...(job.comment !== undefined ? { comment: job.comment } : {}),
});

const summaryOf = (cycle: MockCycle): CycleSummary => ({
  id: cycle.id,
  number: cycle.number,
  state: cycle.state,
  tasks: cycle.tasks.length,
  published: cycle.tasks.filter((task) => state.tasks[task]?.stage === 'published').length,
});

const isCurrent = (cycle: MockCycle) =>
  cycle.state === 'editing' || cycle.state === 'running' || cycle.state === 'done';
const isEditable = (cycle: MockCycle) => cycle.state === 'editing' || cycle.state === 'draft';

function newCycle(cycleState: CycleState): MockCycle {
  const number = Math.max(0, ...state.cycles.map((cycle) => cycle.number)) + 1;
  const cycle = { id: id(), number, state: cycleState, tasks: [] };
  state.cycles.push(cycle);
  return cycle;
}

/** Answers with [value] after saving what changed. */
function saved<T>(value: T): Result<T> {
  save();
  return ok(value);
}

const noSuchCycle = () => fail(404, "There's no such cycle");
const noSuchTask = () => fail(404, "There's no such task");
const findCycle = (cycle: string) => state.cycles.find(({ id: candidate }) => candidate === cycle);

export function listCycles(): Result<CycleSummary[]> {
  if (!state.cycles.some(isCurrent)) {
    newCycle('editing');
    save();
  }
  return ok([...state.cycles].sort((a, b) => a.number - b.number).map(summaryOf));
}

export function getCycle(cycleId: string): Result<Cycle> {
  const cycle = findCycle(cycleId);
  if (cycle === undefined) {
    return noSuchCycle();
  }
  return ok({
    id: cycle.id,
    number: cycle.number,
    state: cycle.state,
    tasks: cycle.tasks.map((taskId) => {
      const task = state.tasks[taskId]!;
      return {
        id: task.id,
        title: task.title,
        stage: task.stage,
        state: latest(task)?.state ?? null,
        dependsOn: task.dependsOn,
      };
    }),
  });
}

export function createCycle(): Result<{ id: string }> {
  return saved({ id: newCycle('draft').id });
}

export function deleteCycle(cycleId: string): Result<void> {
  const cycle = findCycle(cycleId);
  if (cycle === undefined) {
    return noSuchCycle();
  }
  if (cycle.state !== 'draft') {
    return fail(409, 'Only a draft cycle can be deleted');
  }
  state.cycles = state.cycles.filter((candidate) => candidate !== cycle);
  for (const task of cycle.tasks) {
    delete state.tasks[task];
  }
  return saved(undefined);
}

export function runCycle(cycleId: string): Result<void> {
  const cycle = findCycle(cycleId);
  if (cycle === undefined) {
    return noSuchCycle();
  }
  if (cycle.state !== 'editing') {
    return fail(409, 'Only the current cycle being edited can run');
  }
  if (cycle.tasks.length === 0) {
    return fail(409, 'The cycle has no tasks');
  }
  cycle.state = 'running';
  for (const task of cycle.tasks) {
    const mock = state.tasks[task]!;
    if (mock.stage === 'draft') {
      mock.stage = 'waiting';
      for (const repository of mock.repositories) {
        delete repository.title;
        delete repository.description;
      }
    }
  }
  startReady(state, cycle);
  // Carries on with what stopping the cycle interrupted
  for (const task of cycle.tasks) {
    if (latest(state.tasks[task]!)?.state === 'cancelled') {
      retry(task);
    }
  }
  return saved(undefined);
}

export function stopCycle(cycleId: string): Result<void> {
  const cycle = findCycle(cycleId);
  if (cycle === undefined) {
    return noSuchCycle();
  }
  if (cycle.state !== 'running') {
    return fail(409, 'The cycle isn’t running');
  }
  cycle.state = 'editing';
  for (const taskId of cycle.tasks) {
    const task = state.tasks[taskId]!;
    const job = latest(task);
    if (job !== undefined && (job.state === 'queued' || job.state === 'running')) {
      job.state = 'cancelled';
      job.step = null;
      job.partial = null;
    }
    // Only tasks that never started can be redefined; started ones keep where they got to
    if (task.stage === 'waiting') {
      task.stage = 'draft';
    }
  }
  return saved(undefined);
}

export function nextCycle(): Result<{ id: string }> {
  const current = state.cycles.find(isCurrent);
  if (current?.state === 'running') {
    return fail(409, 'Stop the current cycle first');
  }
  if (current !== undefined) {
    current.state = 'past';
  }
  const firstDraft = [...state.cycles]
    .sort((a, b) => a.number - b.number)
    .find((cycle) => cycle.state === 'draft');
  const next = firstDraft ?? newCycle('editing');
  next.state = 'editing';
  return saved({ id: next.id });
}

/** The draft a form describes, or what's wrong with it, as the service checks it. */
function draftOf(
  form: TaskForm,
): Result<Omit<TaskForm, 'repositories'> & { repositories: string[] }> {
  const description = form.description.trim();
  const repositories = [...new Set(form.repositories.map((name) => name.trim()))];
  if (description === '') {
    return fail(400, 'Describe what to do');
  }
  if (repositories.length === 0) {
    return fail(400, 'Pick the repositories it works on');
  }
  if (repositories.length > maxRepositories) {
    return fail(400, `A task may work on at most ${maxRepositories} repositories`);
  }
  const line = form.title.trim() || description.split('\n')[0]!;
  const title = line.length > titleLength ? `${line.slice(0, titleLength)}…` : line;
  return ok({ ...form, title, description, repositories });
}

export function addTask(cycleId: string, form: TaskForm): Result<{ id: string }> {
  const draft = draftOf(form);
  if (!draft.ok) {
    return draft;
  }
  const cycle = findCycle(cycleId);
  if (cycle === undefined) {
    return noSuchCycle();
  }
  if (!isEditable(cycle)) {
    return fail(409, 'The cycle’s graph can’t change now');
  }
  const task: MockTask = {
    id: id(),
    cycle: cycle.id,
    title: draft.value.title,
    description: draft.value.description,
    branch: `codefarm/${slug(draft.value.title)}`,
    aiReview: draft.value.aiReview,
    humanReview: draft.value.humanReview,
    stage: 'draft',
    repositories: draft.value.repositories.map((name) => ({ name })),
    dependsOn: [],
    jobs: [],
    revisions: [],
  };
  state.tasks[task.id] = task;
  cycle.tasks.push(task.id);
  return saved({ id: task.id });
}

/** The task, if it's a draft that can change. */
function draftTask(taskId: string): Result<MockTask> {
  const task = state.tasks[taskId];
  if (task === undefined) {
    return noSuchTask();
  }
  if (task.stage !== 'draft' || !isEditable(cycleOf(state, task))) {
    return fail(409, 'Only a draft task can change');
  }
  return ok(task);
}

export function editTask(taskId: string, form: TaskForm): Result<void> {
  const draft = draftOf(form);
  if (!draft.ok) {
    return draft;
  }
  const task = draftTask(taskId);
  if (!task.ok) {
    return task;
  }
  Object.assign(task.value, {
    title: draft.value.title,
    description: draft.value.description,
    aiReview: draft.value.aiReview,
    humanReview: draft.value.humanReview,
    repositories: draft.value.repositories.map((name) => ({ name })),
  });
  return saved(undefined);
}

export function setDependencies(taskId: string, dependsOn: readonly string[]): Result<void> {
  const task = draftTask(taskId);
  if (!task.ok) {
    return task;
  }
  const cycle = cycleOf(state, task.value);
  if (dependsOn.some((dependency) => !cycle.tasks.includes(dependency))) {
    return fail(400, 'A task can depend only on tasks of its cycle');
  }
  // Whether [from] reaches the task through what it depends on, which would close a loop
  const reaches = (from: string, seen = new Set<string>()): boolean => {
    if (from === taskId) {
      return true;
    }
    if (seen.has(from)) {
      return false;
    }
    seen.add(from);
    return (state.tasks[from]?.dependsOn ?? []).some((next) => reaches(next, seen));
  };
  if (dependsOn.some((dependency) => reaches(dependency))) {
    return fail(409, 'That would make the graph circular');
  }
  task.value.dependsOn = [...new Set(dependsOn)];
  return saved(undefined);
}

export function deleteTask(taskId: string): Result<void> {
  const task = draftTask(taskId);
  if (!task.ok) {
    return task;
  }
  const cycle = cycleOf(state, task.value);
  cycle.tasks = cycle.tasks.filter((candidate) => candidate !== taskId);
  delete state.tasks[taskId];
  for (const other of Object.values(state.tasks)) {
    other.dependsOn = other.dependsOn.filter((dependency) => dependency !== taskId);
  }
  return saved(undefined);
}

export function getTask(taskId: string): Result<Task> {
  const task = state.tasks[taskId];
  if (task === undefined) {
    return noSuchTask();
  }
  return ok({
    id: task.id,
    title: task.title,
    description: task.description,
    branch: task.branch,
    aiReview: task.aiReview,
    humanReview: task.humanReview,
    stage: task.stage,
    repositories: task.repositories,
    dependsOn: task.dependsOn.flatMap((dependency) => {
      const other = state.tasks[dependency];
      return other === undefined ? [] : [link(other)];
    }),
    dependents: Object.values(state.tasks)
      .filter((other) => other.dependsOn.includes(task.id))
      .map(link),
    jobs: task.jobs.map(jobOf),
    revisions: task.revisions,
  });
}

/** The task, if its cycle runs it and it isn't running a job. */
function idleTask(taskId: string): Result<MockTask> {
  const task = state.tasks[taskId];
  if (task === undefined) {
    return noSuchTask();
  }
  if (isBusy(task)) {
    return fail(409, 'The task is running');
  }
  if (cycleOf(state, task).state !== 'running') {
    return fail(409, 'The task can’t do that now');
  }
  return ok(task);
}

export function sendFeedback(
  taskId: string,
  content: string,
  kind: 'changes' | 'question' = 'changes',
): Result<void> {
  if (content.trim() === '') {
    return fail(400, 'Describe what to do');
  }
  const task = idleTask(taskId);
  if (!task.ok) {
    return task;
  }
  if (task.value.stage === 'waiting' || task.value.stage === 'published') {
    return fail(409, 'The task can’t do that now');
  }
  const stage = task.value.stage;
  if (kind === 'question' && stage === 'human_review') {
    startQuestion(task.value, content.trim());
    return saved(undefined);
  }
  startWork(
    task.value,
    content.trim(),
    stage === 'human_review' ? 'human_review' : stage === 'work' ? 'answer' : 'feedback',
  );
  return saved(undefined);
}

export function retry(taskId: string): Result<void> {
  const task = idleTask(taskId);
  if (!task.ok) {
    return task;
  }
  const job = latest(task.value);
  if (job === undefined || (job.state !== 'failed' && job.state !== 'cancelled')) {
    return fail(409, 'There’s nothing to do again');
  }
  switch (job.kind) {
    case 'work':
      startWork(task.value, 'Carry on where you stopped.', 'retry');
      break;
    case 'review':
      startReview(task.value);
      break;
    case 'publish':
      startPublish(task.value, job.trigger);
      break;
  }
  return saved(undefined);
}

export function approve(taskId: string, comment?: string): Result<void> {
  const task = idleTask(taskId);
  if (!task.ok) {
    return task;
  }
  if (task.value.stage !== 'human_review') {
    return fail(409, 'The task isn’t waiting for your review');
  }
  startPublish(task.value, 'approved');
  if (comment?.trim()) {
    latest(task.value)!.comment = comment.trim();
  }
  return saved(undefined);
}

export function cancel(taskId: string): Result<void> {
  const task = state.tasks[taskId];
  if (task === undefined) {
    return noSuchTask();
  }
  const job = latest(task);
  if (job !== undefined && (job.state === 'queued' || job.state === 'running')) {
    job.state = 'cancelled';
    job.step = null;
    job.partial = null;
  }
  return saved(undefined);
}

const repositoryInUse = (name: string) =>
  Object.values(state.tasks).some(
    (task) =>
      task.stage !== 'published' &&
      cycleOf(state, task).state !== 'past' &&
      task.repositories.some((repository) => repository.name === name),
  );

export const getRepositories = () =>
  ok(state.repositories.map((name) => ({ name, inUse: repositoryInUse(name) })));

const repositoryName = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

export function addRepository(name: string): Result<void> {
  const trimmed = name.trim();
  if (!repositoryName.test(trimmed)) {
    return fail(400, 'Name the repository as owner/name');
  }
  if (state.repositories.some((listed) => listed.toLowerCase() === trimmed.toLowerCase())) {
    return fail(409, 'The repository is listed already');
  }
  state.repositories.push(trimmed);
  return saved(undefined);
}

export function removeRepository(name: string): Result<void> {
  if (!state.repositories.includes(name)) {
    return fail(404, "There's no such repository listed");
  }
  if (repositoryInUse(name)) {
    return fail(409, 'A task that wasn’t published works on it');
  }
  state.repositories = state.repositories.filter((listed) => listed !== name);
  return saved(undefined);
}

export const getApiKeys = () => ok(state.apiKeys);

export function createApiKey(name: string): Result<{ key: string }> {
  if (name.trim() === '') {
    return fail(400, 'Name the key');
  }
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789';
  const bytes = crypto.getRandomValues(new Uint8Array(32));
  const key = `cf_${Array.from(bytes, (byte) => alphabet[byte % alphabet.length]).join('')}`;
  state.apiKeys.push({
    id: id(),
    name: name.trim(),
    prefix: key.slice(0, 7),
    createdAt: new Date().toISOString(),
    lastUsedAt: null,
  });
  return saved({ key });
}

export function revokeApiKey(keyId: string): Result<void> {
  const before = state.apiKeys.length;
  state.apiKeys = state.apiKeys.filter((key) => key.id !== keyId);
  if (state.apiKeys.length === before) {
    return fail(404, "There's no such key");
  }
  return saved(undefined);
}
