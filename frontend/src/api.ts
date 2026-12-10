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
 * What a task is doing: it waits for the tasks it depends on to be published, its agent works on
 * it, an AI or the person reviews the work it submitted, or the work is being published, or was.
 */
export type Stage = 'waiting' | 'work' | 'ai_review' | 'human_review' | 'publish' | 'published';

/** Another task, related to the one seen. */
export type TaskLink = { readonly id: string; readonly title: string; readonly stage: Stage };

export type TaskSummary = {
  readonly id: string;
  readonly title: string;
  /** When it last changed, in milliseconds since the epoch. */
  readonly updatedAt: number;
  readonly stage: Stage;
  /** How its latest job went. */
  readonly state?: JobState | null;
};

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
};

/**
 * A repository the task works on, as `owner/name` on GitHub, what the agent submitted there, to be
 * published with its title and description, and its pull request, once published.
 */
export type Repository = {
  readonly name: string;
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
};

/**
 * How a new task goes: the reviews its work goes through before it's published, and the tasks it
 * depends on, whose published work it waits for and builds on.
 */
export type TaskOptions = {
  readonly aiReview: boolean;
  readonly humanReview: boolean;
  readonly dependsOn: readonly string[];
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
  const response = await fetch(`/api/tasks${path}`, {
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

export const listTasks = () => call<TaskSummary[]>('GET', '');

export const getTask = (id: string) => call<Task>('GET', `/${id}`);

/** Creates a task, working on the repositories its description links to, and runs it. */
export const createTask = async (description: string, options: TaskOptions) =>
  (await call<{ id: string }>('POST', '', { description, ...options })).id;

/** Has the task's agent work on it again, with feedback on what it did. */
export const sendFeedback = (id: string, content: string) =>
  call<void>('POST', `/${id}/feedback`, { content });

/** Does the task's stage again, e.g. after its job failed. */
export const retry = (id: string) => call<void>('POST', `/${id}/retry`);

/** Approves the work submitted on a task waiting for the person's review, to publish it. */
export const approve = (id: string) => call<void>('POST', `/${id}/approve`);

export const cancel = (id: string) => call<void>('POST', `/${id}/cancel`);

export const deleteTask = (id: string) => call<void>('DELETE', `/${id}`);
