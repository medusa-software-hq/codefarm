// The service's RPC API, and the shapes the UI draws. The UI came from the prototype, whose shapes
// it keeps for now; the functions below read gen2's dumps into them

/** A call of a tool the agent made, which a `tool` message with the same `id` answers. */
export type ToolCall = {
  readonly id: string;
  readonly function: { readonly name: string; readonly arguments: string };
};

/** A message of a task's log, in the shape of OpenAI's chat completions API. */
export type Message = {
  readonly role: 'user' | 'assistant' | 'tool';
  readonly content?: string;
  readonly tool_calls?: readonly ToolCall[];
  readonly tool_call_id?: string;
};

export type JobState = 'queued' | 'running' | 'done' | 'failed' | 'cancelled';

/**
 * What a task is doing: it's a draft while its cycle is edited, it waits for the tasks it depends
 * on to be published, its agent works on it, an AI or the person reviews the work it submitted, or
 * the work is being published, or was.
 */
export type Stage =
  | 'draft'
  | 'waiting'
  | 'work'
  | 'ai_review'
  | 'human_review'
  | 'publish'
  | 'published';

/** Another task, related to the one seen. */
export type TaskLink = { readonly id: string; readonly title: string; readonly stage: Stage };

/** A task as its cycle's graph shows it. */
export type TaskNode = {
  readonly id: string;
  readonly title: string;
  readonly stage: Stage;
  /** How its latest job went. */
  readonly state: JobState | null;
  /** The tasks it depends on: the graph's edges into it. */
  readonly dependsOn: readonly string[];
};

/**
 * Where a cycle is in the person's sequence: `past`; the current one, being edited, running, or
 * done once all its tasks were published; or a draft of one to come. Only the current cycle runs,
 * and a cycle's graph changes only while it's a draft or the current one being edited.
 */
export type CycleState = 'past' | 'editing' | 'running' | 'done' | 'draft';

/** A cycle of the person's sequence, as its list shows it. */
export type CycleSummary = {
  readonly id: string;
  /** Where it is in the sequence, from 1. */
  readonly number: number;
  readonly state: CycleState;
  /** How many tasks it has. */
  readonly tasks: number;
  /** How many of them were published. */
  readonly published: number;
};

export type Cycle = {
  readonly id: string;
  readonly number: number;
  readonly state: CycleState;
  /** Its tasks, in the order they were added. */
  readonly tasks: readonly TaskNode[];
};

/** Whether a cycle in [state] is the current one. */
export const isCurrent = (state: CycleState) =>
  state === 'editing' || state === 'running' || state === 'done';

/** Whether a cycle in [state] has a graph that can change. */
export const isEditable = (state: CycleState) => state === 'editing' || state === 'draft';

/** A job of a task: a run of its agent, a review by an AI, or publishing it. */
export type Job = {
  readonly kind: 'work' | 'review' | 'publish';
  readonly state: JobState;
  /** What the agent is writing. */
  readonly partial?: string | null;
  /** What the worker is doing besides asking the model, e.g. starting the sandbox. */
  readonly step?: string | null;
  readonly error?: string | null;
  /** What a review concluded: whether it approved the work, or asked for changes. */
  readonly approved?: boolean | null;
  /** Its log: what started it, and what its agent did. */
  readonly messages: readonly Message[];
  /**
   * What started it, which the redesign's timeline sorts jobs by: the cycle running (`start`), the
   * person answering the agent (`answer`), an AI review asking for changes (`ai_review`), the
   * person's review doing so (`human_review`), other feedback, a retry, work submitted for review
   * or publishing (`submitted`), or the person approving it (`approved`). Proposed; only the fake
   * backend answers it.
   */
  readonly trigger?: JobTrigger;
  /** When it started and ended, as ISO 8601. Proposed; only the fake backend answers them. */
  readonly startedAt?: string;
  readonly endedAt?: string | null;
  /** The revision it looked at, for a review or a question; the one it made, for the agent's work. Proposed. */
  readonly revision?: number | null;
  readonly produced?: number | null;
  /** The person's comment on approving, kept for the record; nothing acts on it. Proposed. */
  readonly comment?: string | null;
};

export type Checks = 'running' | 'passed' | 'failed';

/**
 * A revision of the task's work: the head commit of its pull request in each repository, once CI
 * passed in all of them, which is what a review round looks at. Proposed; only the fake backend
 * answers it.
 */
export type Revision = {
  readonly number: number;
  readonly createdAt: string;
  readonly repositories: readonly {
    readonly name: string;
    readonly number: number;
    readonly url: string;
    readonly sha: string;
    readonly checks: Checks;
    /** The same repository's head in the revision before, to compare with. */
    readonly previousSha: string | null;
  }[];
};

export type JobTrigger =
  | 'question'
  | 'start'
  | 'answer'
  | 'ai_review'
  | 'human_review'
  | 'feedback'
  | 'retry'
  | 'submitted'
  | 'approved';

/**
 * A repository the task works on, as `owner/name` on GitHub, what the agent submitted there, to be
 * published with its title and description, and its pull request, once published.
 */
export type Repository = {
  readonly name: string;
  /** Its pull request's number, opened as a draft at the agent's first push. Proposed. */
  readonly number?: number | null;
  /** Whether the pull request is still a draft, until the task is published. Proposed. */
  readonly draft?: boolean;
  /** The branch's head commit, and how CI went on it. Proposed. */
  readonly headSha?: string | null;
  readonly checks?: Checks | null;
  readonly title?: string | null;
  readonly description?: string | null;
  readonly pullRequestUrl?: string | null;
};

export type Task = {
  readonly id: string;
  readonly title: string;
  readonly description: string;
  /** The branch the task's work is submitted to, in each of its repositories. */
  readonly branch: string;
  /** Whether an AI reviews its work before it's published: always, in gen2. */
  readonly aiReview: boolean;
  /** Whether the person reviews its work before it's published: always, in gen2. */
  readonly humanReview: boolean;
  readonly stage: Stage;
  readonly repositories: readonly Repository[];
  /** The tasks it depends on, whose published work it builds on. */
  readonly dependsOn: readonly TaskLink[];
  /** The tasks that depend on it. */
  readonly dependents: readonly TaskLink[];
  /** Its jobs, in order. */
  readonly jobs: readonly Job[];
  /** The revisions its agent made, in order. Proposed. */
  readonly revisions?: readonly Revision[];
};

/**
 * A draft task, as the person writes it: its title, named after its description's first line if
 * it's left blank, what to do, the listed repositories it works on, and the reviews its work goes
 * through before it's published.
 */
export type TaskForm = {
  readonly title: string;
  readonly description: string;
  /** The repositories it works on, as `owner/name`, each listed. */
  readonly repositories: readonly string[];
  readonly aiReview: boolean;
  readonly humanReview: boolean;
};

export const isRunning = (state: JobState | null | undefined) =>
  state === 'queued' || state === 'running';

// --- The wire: what gen2's service answers ---------------------------------------------------

type WireCycleState = 'past' | 'stopped' | 'running' | 'done' | 'draft';

type WireStage =
  | 'draft'
  | 'waiting'
  | 'work'
  | 'aiReview'
  | 'humanReview'
  | 'publication'
  | 'published';

type WireCycleSummary = {
  readonly id: string;
  readonly index: number;
  readonly state: WireCycleState;
  readonly progressSummary: {
    readonly taskCount: number;
    readonly inHumanReviewCount: number;
    readonly publishedCount: number;
  };
};

type WireTaskDump = {
  readonly id: string;
  readonly definition: {
    readonly title: string;
    readonly spec: string;
    readonly branch: string;
    readonly repositories: readonly string[];
    readonly dependencies: readonly string[];
  };
  readonly stage: WireStage;
  /** Null while the task is pending. Reviews and publication come with later steps of gen2. */
  readonly executionDump: WireExecutionDump | null;
};

type WireAttemptState =
  | { readonly type: 'inProgress'; readonly stuck: boolean }
  | {
      readonly type: 'finished';
      readonly revision: WireRevision;
    };

type WireAttemptDump = {
  readonly id: string;
  readonly runId: string;
  readonly startedAt: string;
  readonly state: WireAttemptState;
};

type WireRevision = {
  readonly number: number;
  readonly submittedAt: string;
  readonly summary: string;
};

type WireAiReviewRound = {
  readonly reviewedRevision: WireRevision;
  readonly runId: string;
  readonly state:
    | { readonly type: 'running'; readonly stuck: boolean }
    | { readonly type: 'approved' }
    | {
        readonly type: 'changesRequested';
        readonly changeRequestMessage: string;
        readonly followUpAttemptDump: WireAttemptDump;
      };
};

type WireInquiry = {
  readonly questionMessage: string;
  readonly runId: string;
  readonly state:
    | { readonly type: 'running'; readonly stuck: boolean }
    | { readonly type: 'answered'; readonly answerMessage: string };
};

type WireHumanReviewRound = {
  readonly reviewedRevision: WireRevision;
  readonly inquiryDumps: readonly WireInquiry[];
  readonly state:
    | { readonly type: 'inReview' }
    | { readonly type: 'approved' }
    | {
        readonly type: 'changesRequested';
        readonly changeRequestMessage: string;
        readonly followUpAttemptDump: WireAttemptDump;
      };
};

type WirePublication = {
  readonly state:
    | { readonly type: 'inProgress'; readonly stuck: boolean }
    | { readonly type: 'finished'; readonly finishedAt: string };
};

type WireExecutionDump = {
  readonly initialAttemptDump: WireAttemptDump;
  readonly aiReviewDump: { readonly roundDumps: readonly WireAiReviewRound[] } | null;
  readonly humanReviewDump: { readonly roundDumps: readonly WireHumanReviewRound[] } | null;
  readonly publicationDump: WirePublication | null;
};

type WireCycleDump = {
  readonly id: string;
  readonly index: number;
  readonly state: WireCycleState;
  readonly taskDumpById: Readonly<Record<string, WireTaskDump>>;
};

/** An error the service answered, with a stable [code] to switch on. */
export class ApiError extends Error {
  constructor(
    readonly code: string,
    message: string,
  ) {
    super(message);
  }
}

/** Reads the service's error, if its answer has one. */
async function errorOf(method: string, response: Response): Promise<ApiError> {
  try {
    const body: unknown = await response.json();
    if (typeof body === 'object' && body !== null && 'error' in body) {
      const { code, message } = body.error as { code: string; message: string };
      return new ApiError(code, message);
    }
  } catch {
    // Not the service's JSON, e.g. the Gateway's own page
  }
  return new ApiError('unknown', `${method} answered ${response.status}.`);
}

/**
 * Calls a method of the service's RPC API, at `/api/<method>`, by `POST`, with its request as a
 * JSON body.
 */
async function call<Response>(method: string, request: object = {}): Promise<Response> {
  const response = await fetch(`/api/${method}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(request),
  });
  if (!response.ok) {
    throw await errorOf(method, response);
  }
  return (await response.json()) as Response;
}

const cycleStateOf = (state: WireCycleState): CycleState =>
  state === 'stopped' ? 'editing' : state;

const stageOf: Record<WireStage, Stage> = {
  draft: 'draft',
  waiting: 'waiting',
  work: 'work',
  aiReview: 'ai_review',
  humanReview: 'human_review',
  publication: 'publish',
  published: 'published',
};

const summaryOf = (summary: WireCycleSummary): CycleSummary => ({
  id: summary.id,
  number: summary.index,
  state: cycleStateOf(summary.state),
  tasks: summary.progressSummary.taskCount,
  published: summary.progressSummary.publishedCount,
});

type WireRunItem =
  | { readonly type: 'message'; readonly text: string }
  | { readonly type: 'reasoning'; readonly text: string }
  | {
      readonly type: 'toolCall';
      readonly id: string;
      readonly tool: string;
      readonly arguments: Readonly<Record<string, unknown>>;
    }
  | { readonly type: 'toolOutput'; readonly callId: string; readonly output: unknown };

/** A run's items as the prototype's messages: text and calls of one turn become one message. */
function messagesOf(items: readonly WireRunItem[]): Message[] {
  const messages: Message[] = [];
  for (const item of items) {
    const last = messages.at(-1);
    switch (item.type) {
      case 'reasoning':
        break;
      case 'message':
        if (item.text !== '') {
          messages.push({ role: 'assistant', content: item.text });
        }
        break;
      case 'toolCall': {
        const call = {
          id: item.id,
          function: { name: item.tool, arguments: JSON.stringify(item.arguments) },
        };
        if (last?.role === 'assistant') {
          messages[messages.length - 1] = {
            ...last,
            tool_calls: [...(last.tool_calls ?? []), call],
          };
        } else {
          messages.push({ role: 'assistant', tool_calls: [call] });
        }
        break;
      }
      case 'toolOutput':
        messages.push({
          role: 'tool',
          tool_call_id: item.callId,
          content: typeof item.output === 'string' ? item.output : JSON.stringify(item.output),
        });
        break;
    }
  }
  return messages;
}

/** The items of a task's run, in order. */
const listRunItems = async (runId: string) =>
  (
    await call<{ items: { readonly item: WireRunItem }[] }>('listRunItems', { id: runId })
  ).items.map((it) => it.item);

/** An attempt as the prototype's job: a stuck one shows as failed, as it waits for an operator. */
const attemptJobOf = (attempt: WireAttemptDump, messages: readonly Message[] = []): Job =>
  attempt.state.type === 'inProgress'
    ? {
        kind: 'work',
        state: attempt.state.stuck ? 'failed' : 'running',
        error: attempt.state.stuck ? 'The work stopped being retried.' : null,
        messages,
        trigger: 'start',
        startedAt: attempt.startedAt,
      }
    : {
        kind: 'work',
        state: 'done',
        messages: [...messages, { role: 'assistant', content: attempt.state.revision.summary }],
        trigger: 'start',
        startedAt: attempt.startedAt,
        endedAt: attempt.state.revision.submittedAt,
        produced: attempt.state.revision.number,
      };

/** An AI review round as the prototype's review job. */
const roundJobOf = (round: WireAiReviewRound, messages: readonly Message[] = []): Job => ({
  kind: 'review',
  state: round.state.type !== 'running' ? 'done' : round.state.stuck ? 'failed' : 'running',
  error:
    round.state.type === 'running' && round.state.stuck
      ? 'The review stopped being retried.'
      : null,
  approved: round.state.type === 'running' ? null : round.state.type === 'approved',
  comment: round.state.type === 'changesRequested' ? round.state.changeRequestMessage : null,
  messages,
  trigger: 'submitted',
  revision: round.reviewedRevision.number,
});

/** A question the person asked during their review, as the prototype's job: the question first. */
const inquiryJobOf = (
  inquiry: WireInquiry,
  revision: number,
  messages: readonly Message[],
): Job => ({
  kind: 'work',
  state: inquiry.state.type === 'answered' ? 'done' : inquiry.state.stuck ? 'failed' : 'running',
  error:
    inquiry.state.type === 'running' && inquiry.state.stuck
      ? 'The answer stopped being retried.'
      : null,
  messages: [
    { role: 'user', content: inquiry.questionMessage },
    ...messages,
    ...(inquiry.state.type === 'answered'
      ? [{ role: 'assistant' as const, content: inquiry.state.answerMessage }]
      : []),
  ],
  trigger: 'question',
  revision,
});

/** Publishing the approved work, as the prototype's job. */
const publishJobOf = (publication: WirePublication): Job => ({
  kind: 'publish',
  state:
    publication.state.type === 'finished' ? 'done' : publication.state.stuck ? 'failed' : 'running',
  error:
    publication.state.type === 'inProgress' && publication.state.stuck
      ? 'Publishing stopped being retried.'
      : null,
  messages: [],
  trigger: 'approved',
  endedAt: publication.state.type === 'finished' ? publication.state.finishedAt : null,
});

/**
 * A task's work in order: its attempts, the AI's rounds between them, then the person's rounds with
 * their questions and the attempts they asked for, and publication; each with its run, if any.
 */
type Step =
  | {
      readonly kind: 'attempt';
      readonly dump: WireAttemptDump;
      readonly trigger: JobTrigger;
      /** The person's request that started it, shown first. */
      readonly request?: string;
    }
  | { readonly kind: 'round'; readonly dump: WireAiReviewRound }
  | { readonly kind: 'inquiry'; readonly dump: WireInquiry; readonly revision: number }
  | { readonly kind: 'publish'; readonly dump: WirePublication };

/** The run a step's log comes from; publication has none. */
const runOf = (step: Step): string | null => {
  switch (step.kind) {
    case 'publish':
      return null;
    case 'attempt':
    case 'round':
    case 'inquiry':
      return step.dump.runId;
  }
};

function stepsOf(task: WireTaskDump): Step[] {
  const execution = task.executionDump;
  if (execution === null) {
    return [];
  }
  const steps: Step[] = [{ kind: 'attempt', dump: execution.initialAttemptDump, trigger: 'start' }];
  for (const round of execution.aiReviewDump?.roundDumps ?? []) {
    steps.push({ kind: 'round', dump: round });
    if (round.state.type === 'changesRequested') {
      steps.push({ kind: 'attempt', dump: round.state.followUpAttemptDump, trigger: 'ai_review' });
    }
  }
  for (const round of execution.humanReviewDump?.roundDumps ?? []) {
    for (const inquiry of round.inquiryDumps) {
      steps.push({ kind: 'inquiry', dump: inquiry, revision: round.reviewedRevision.number });
    }
    if (round.state.type === 'changesRequested') {
      steps.push({
        kind: 'attempt',
        dump: round.state.followUpAttemptDump,
        trigger: 'human_review',
        request: round.state.changeRequestMessage,
      });
    }
  }
  if (execution.publicationDump !== null) {
    steps.push({ kind: 'publish', dump: execution.publicationDump });
  }
  return steps;
}

function jobOf(step: Step, messages: readonly Message[] = []): Job {
  switch (step.kind) {
    case 'attempt': {
      const request: Message[] =
        step.request === undefined ? [] : [{ role: 'user', content: step.request }];
      return { ...attemptJobOf(step.dump, [...request, ...messages]), trigger: step.trigger };
    }
    case 'round':
      return roundJobOf(step.dump, messages);
    case 'inquiry':
      return inquiryJobOf(step.dump, step.revision, messages);
    case 'publish':
      return publishJobOf(step.dump);
  }
}

/** The attempt the person reviews: the task's last, submitted. */
function reviewedAttemptOf(task: WireTaskDump): string {
  const attempt = stepsOf(task)
    .flatMap((step) => (step.kind === 'attempt' ? [step.dump] : []))
    .at(-1);
  if (task.stage !== 'humanReview' || attempt === undefined) {
    throw new ApiError('not_in_human_review', "The task isn't waiting for your review.");
  }
  return attempt.id;
}

const jobsOf = (task: WireTaskDump): Job[] => stepsOf(task).map((step) => jobOf(step));

const cycleOf = (dump: WireCycleDump): Cycle => ({
  id: dump.id,
  number: dump.index,
  state: cycleStateOf(dump.state),
  tasks: Object.values(dump.taskDumpById).map((task) => ({
    id: task.id,
    title: task.definition.title,
    stage: stageOf[task.stage],
    state: jobsOf(task).at(-1)?.state ?? null,
    dependsOn: task.definition.dependencies,
  })),
});

function taskOf(dump: WireCycleDump, id: string): Task {
  const tasks = dump.taskDumpById;
  const task = tasks[id];
  if (task === undefined) {
    throw new ApiError('no_such_task', 'There is no such task.');
  }
  const link = (other: WireTaskDump): TaskLink => ({
    id: other.id,
    title: other.definition.title,
    stage: stageOf[other.stage],
  });
  return {
    id: task.id,
    title: task.definition.title,
    description: task.definition.spec,
    branch: task.definition.branch,
    aiReview: true,
    humanReview: true,
    stage: stageOf[task.stage],
    repositories: task.definition.repositories.map((name) => ({ name })),
    dependsOn: task.definition.dependencies.flatMap((dependency) => {
      const other = tasks[dependency];
      return other === undefined ? [] : [link(other)];
    }),
    dependents: Object.values(tasks)
      .filter((other) => other.definition.dependencies.includes(id))
      .map(link),
    jobs: jobsOf(task),
    revisions: [],
  };
}

/** Which cycle each task read so far is in, to read a task through its cycle's dump. */
const cycleOfTask = new Map<string, string>();

async function dumpCycle(id: string): Promise<WireCycleDump> {
  const { cycleDump } = await call<{ cycleDump: WireCycleDump }>('dumpCycle', { id });
  for (const taskId of Object.keys(cycleDump.taskDumpById)) {
    cycleOfTask.set(taskId, cycleDump.id);
  }
  return cycleDump;
}

/** Refuses what later steps of gen2 bring, rather than calling methods the service lacks. */
const notYet = (what: string) =>
  Promise.reject(new ApiError('not_yet', `${what} comes in a later step of gen2.`));

// --- The methods ----------------------------------------------------------------------------

/** The person's cycles, in order; the service gives someone new a current one to plan in. */
export const listCycles = async () =>
  (await call<{ cycleSummaries: WireCycleSummary[] }>('summarizeCycles')).cycleSummaries.map(
    summaryOf,
  );

export const getCycle = async (id: string) => cycleOf(await dumpCycle(id));

/** Adds a draft cycle after the last, to plan what comes after the current one. */
export const createCycle = async () => (await call<{ id: string }>('createCycle')).id;

/** Deletes a draft cycle, with its tasks. */
export const deleteCycle = (id: string) => call<object>('deleteCycle', { id }).then(() => {});

/** Runs the current cycle, starting its tasks as their dependencies are published. */
export const runCycle = (id: string) => call<object>('runCycle', { id }).then(() => {});

/** Stops the running cycle: no new tasks start, and those that started carry on. */
export const stopCycle = (id: string) => call<object>('stopCycle', { id }).then(() => {});

/**
 * Starts the next cycle, once the current one isn't running: the current one becomes past, and the
 * first draft current, or a new one.
 */
export const nextCycle = async () => (await call<{ id: string }>('startNextCycle')).id;

/** Adds a draft task to a cycle whose graph can change. */
export const addTask = async (cycle: string, form: TaskForm) =>
  (
    await call<{ id: string }>('createTask', {
      cycleId: cycle,
      title: form.title,
      spec: form.description,
      repositories: form.repositories,
    })
  ).id;

export const editTask = (id: string, form: TaskForm) =>
  call<object>('updateTask', {
    id,
    title: form.title,
    spec: form.description,
    repositories: form.repositories,
  }).then(() => {});

/** Sets the tasks a draft task depends on, whose published work it builds on. */
export const setDependencies = (id: string, dependsOn: readonly string[]) =>
  call<object>('setTaskDependencies', { id, dependsOn }).then(() => {});

export const deleteTask = (id: string) => call<object>('deleteTask', { id }).then(() => {});

/** A task, read through its cycle's dump: the board and the panel come from the same snapshot. */
export async function getTask(id: string): Promise<Task> {
  const cycle = cycleOfTask.get(id);
  if (cycle === undefined) {
    throw new ApiError('no_such_task', 'There is no such task.');
  }
  const dump = await dumpCycle(cycle);
  const task = taskOf(dump, id);
  const wire = dump.taskDumpById[id];
  if (wire === undefined) {
    return task;
  }
  const jobs = await Promise.all(
    stepsOf(wire).map(async (step) => {
      const run = runOf(step);
      return jobOf(step, run === null ? [] : messagesOf(await listRunItems(run)));
    }),
  );
  return { ...task, jobs };
}

/** The attempt the person reviews in the task, read afresh. */
async function reviewedAttempt(task: string): Promise<string> {
  const cycle = cycleOfTask.get(task);
  const wire = cycle === undefined ? undefined : (await dumpCycle(cycle)).taskDumpById[task];
  if (wire === undefined) {
    throw new ApiError('no_such_task', 'There is no such task.');
  }
  return reviewedAttemptOf(wire);
}

/** Asks the agent a question, or requests changes, during the person's review of a task. */
export async function sendFeedback(id: string, content: string, kind?: 'changes' | 'question') {
  const attemptId = await reviewedAttempt(id);
  if (kind === 'question') {
    await call<object>('askInquiry', { attemptId, question: content });
  } else {
    await call<object>('submitHumanReview', {
      attemptId,
      verdict: { type: 'changesRequested', feedback: content },
    });
  }
}

export const retry = (_id: string) => notYet('Retrying');

/** Approves the task's work, which publishes it; the comment isn't kept. */
export async function approve(id: string, _comment?: string) {
  const attemptId = await reviewedAttempt(id);
  await call<object>('submitHumanReview', { attemptId, verdict: { type: 'approved' } });
}

export const cancel = (_id: string) => notYet('Stopping a task');

/** A repository Codefarm's tasks may work on, as `owner/name` on GitHub. */
export type ListedRepository = {
  readonly name: string;
  /** Whether an unpublished task works on it, so it can't be removed now. */
  readonly inUse?: boolean;
};

/** How many repositories one task may work on: the service's limit, shown up front. */
export const maxTaskRepositories = 5;

/** The repositories tasks may work on, by name. */
export const getRepositories = async () =>
  (await call<{ repositoryDumps: ListedRepository[] }>('dumpRepositories')).repositoryDumps;

/** Lists a repository, as `owner/name`, for tasks to work on. */
export const addRepository = (name: string) =>
  call<object>('addRepository', { name }).then(() => {});

/** Takes a repository off the list, unless a task that wasn't published works on it. */
export const removeRepository = (name: string) =>
  call<object>('removeRepository', { name }).then(() => {});

/** An API key, which a program calls the API with, acting as the person who made it. */
export type ApiKey = {
  readonly id: string;
  readonly name: string;
  /** The key's first characters, to recognize it by: the key itself isn't kept. */
  readonly prefix: string;
  readonly createdAt: string;
  /** When it was last used, to the minute, if it was. */
  readonly lastUsedAt: string | null;
};

/** The person's API keys, oldest first. */
export const getApiKeys = async () =>
  (await call<{ apiKeyDumps: ApiKey[] }>('dumpApiKeys')).apiKeyDumps;

/**
 * Makes an API key, answering with the key itself, which is shown this once. A program sends it as
 * `Authorization: Bearer <key>`.
 */
export const createApiKey = async (name: string) =>
  (await call<{ key: string }>('createApiKey', { name })).key;

export const revokeApiKey = (id: string) => call<object>('revokeApiKey', { id }).then(() => {});

/**
 * Calls [onChange] whenever the cycle may have changed, and once on connecting, until [signal]
 * aborts: server-sent events over `POST`, read with fetch streaming, which has none of
 * `EventSource`'s reconnection, so it reconnects by itself after a pause.
 */
export async function observeCycle(id: string, onChange: () => void, signal: AbortSignal) {
  // Read afresh each time, as fetch can abort it while this waits
  const aborted = () => signal.aborted;
  while (!aborted()) {
    try {
      const response = await fetch('/api/observeCycle', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id }),
        signal,
      });
      if (!response.ok || response.body === null) {
        throw await errorOf('observeCycle', response);
      }
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = '';
      for (;;) {
        const { done, value } = await reader.read();
        if (done) {
          break;
        }
        buffer += value;
        let end: number;
        while ((end = buffer.indexOf('\n\n')) !== -1) {
          const event = buffer.slice(0, end);
          buffer = buffer.slice(end + 2);
          if (event.split('\n').includes('event: changed')) {
            onChange();
          }
        }
      }
    } catch {
      // Lost, or refused; read again after the pause, as a signal is only a hint
    }
    if (!aborted()) {
      onChange();
      await new Promise((resolve) => setTimeout(resolve, 3000));
    }
  }
}
