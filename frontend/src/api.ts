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

export type TaskSummary = {
  readonly id: string;
  readonly title: string;
  /** When it last changed, in milliseconds since the epoch. */
  readonly updatedAt: number;
  /** How its latest run went. */
  readonly state?: JobState | null;
};

/** How the latest run of a task is going. */
export type Job = {
  readonly state: JobState;
  /** What the agent is writing. */
  readonly partial?: string;
  /** What the worker is doing besides asking the model, e.g. starting the sandbox. */
  readonly step?: string;
  readonly error?: string;
};

/** A repository the task works on, as `owner/name` on GitHub, and its pull request, once opened. */
export type Repository = { readonly name: string; readonly pullRequestUrl?: string | null };

export type Task = {
  readonly id: string;
  readonly title: string;
  readonly description: string;
  /** The branch the task publishes to, in each of its repositories. */
  readonly branch: string;
  readonly repositories: readonly Repository[];
  /** The agent's log: the description, any feedback, and what the agent did. */
  readonly messages: readonly Message[];
  /** Its latest run. */
  readonly job: Job | null;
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
export const createTask = async (description: string) =>
  (await call<{ id: string }>('POST', '', { description })).id;

/** Runs the task again, with feedback on what it did. */
export const sendFeedback = (id: string, content: string) =>
  call<void>('POST', `/${id}/feedback`, { content });

export const retry = (id: string) => call<void>('POST', `/${id}/retry`);

export const cancel = (id: string) => call<void>('POST', `/${id}/cancel`);

export const deleteTask = (id: string) => call<void>('DELETE', `/${id}`);
