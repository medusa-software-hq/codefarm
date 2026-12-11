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
  /** Whether an AI reviews its work before it's published. */
  readonly aiReview: boolean;
  /** Whether the person reviews its work before it's published, after any AI review. */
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

/** Reads the service's error message, if its answer has one. */
async function errorOf(response: Response): Promise<string> {
  try {
    const body: unknown = await response.json();
    if (typeof body === 'object' && body !== null && 'error' in body) {
      return String(body.error);
    }
  } catch {
    // Not the service's JSON, e.g. the Gateway's own page
  }
  return `The service answered ${response.status}.`;
}

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await fetch(`/api${path}`, {
    method,
    ...(body === undefined
      ? {}
      : { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }),
  });

  if (!response.ok) {
    throw new Error(await errorOf(response));
  }

  return (
    response.status === 200 || response.status === 201 ? await response.json() : undefined
  ) as T;
}

/** The person's cycles, in order, with a current one to edit if they had none. */
export const listCycles = () => call<CycleSummary[]>('GET', '/cycles');

export const getCycle = (id: string) => call<Cycle>('GET', `/cycles/${id}`);

/** Adds a draft cycle after the last, to plan what comes after the current one. */
export const createCycle = async () => (await call<{ id: string }>('POST', '/cycles')).id;

/** Deletes a draft cycle, with its tasks. */
export const deleteCycle = (id: string) => call<void>('DELETE', `/cycles/${id}`);

/** Runs the current cycle, starting its tasks as their dependencies are published. */
export const runCycle = (id: string) => call<void>('POST', `/cycles/${id}/run`);

/** Stops the running cycle, taking it back to editing, its tasks to drafts. */
export const stopCycle = (id: string) => call<void>('POST', `/cycles/${id}/stop`);

/**
 * Starts the next cycle, once the current one isn't running: the current one becomes past, and the
 * first draft current, or a new one.
 */
export const nextCycle = async () => (await call<{ id: string }>('POST', '/cycles/next')).id;

/** Adds a draft task to a cycle whose graph can change. */
export const addTask = async (cycle: string, form: TaskForm) =>
  (await call<{ id: string }>('POST', `/cycles/${cycle}/tasks`, form)).id;

export const editTask = (id: string, form: TaskForm) => call<void>('PUT', `/tasks/${id}`, form);

/** Sets the tasks a draft task depends on, whose published work it builds on. */
export const setDependencies = (id: string, dependsOn: readonly string[]) =>
  call<void>('PUT', `/tasks/${id}/dependencies`, { dependsOn });

export const deleteTask = (id: string) => call<void>('DELETE', `/tasks/${id}`);

export const getTask = (id: string) => call<Task>('GET', `/tasks/${id}`);

/** Has the task's agent work on it again, with feedback on what it did. */
export const sendFeedback = (
  id: string,
  content: string,
  kind: 'changes' | 'question' = 'changes',
) => call<void>('POST', `/tasks/${id}/feedback`, { content, kind });

/** Does the task's stage again, e.g. after its job failed. */
export const retry = (id: string) => call<void>('POST', `/tasks/${id}/retry`);

/** Approves the work submitted on a task waiting for the person's review, to publish it. */
/** Approves the work; a comment is kept with the approval, for the record, but nothing acts on it. Proposed. */
export const approve = (id: string, comment?: string) =>
  call<void>('POST', `/tasks/${id}/approve`, comment ? { comment } : undefined);

/** Stops the task's job. */
export const cancel = (id: string) => call<void>('POST', `/tasks/${id}/cancel`);

/** A repository Codefarm's tasks may work on, as `owner/name` on GitHub. */
export type ListedRepository = {
  readonly name: string;
  /** Whether an unpublished task works on it, so it can't be removed now. Proposed. */
  readonly inUse?: boolean;
};

/** How many repositories one task may work on. Proposed: the service's limit, shown up front. */
export const maxTaskRepositories = 5;

/** The repositories tasks may work on, by name. */
export const getRepositories = () => call<ListedRepository[]>('GET', '/repositories');

/** Lists a repository, as `owner/name`, for tasks to work on. */
export const addRepository = (name: string) => call<void>('POST', '/repositories', { name });

/** Takes a repository off the list, unless a task that wasn't published works on it. */
export const removeRepository = (name: string) => call<void>('DELETE', `/repositories/${name}`);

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
export const getApiKeys = () => call<ApiKey[]>('GET', '/api-keys');

/** Makes an API key, answering with the key itself, which is shown this once. */
export const createApiKey = async (name: string) =>
  (await call<{ key: string }>('POST', '/api-keys', { name })).key;

export const revokeApiKey = (id: string) => call<void>('DELETE', `/api-keys/${id}`);
