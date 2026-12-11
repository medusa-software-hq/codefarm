import type { Job, ToolCall } from '../api.ts';

/** Whether [job] is queued or running. */
export const isLive = (job: Job | undefined) => job?.state === 'queued' || job?.state === 'running';

/** The last thing the agent said in [job], e.g. its summary. */
export function lastWords(job: Job | undefined): string | null {
  const said = job?.messages.filter((message) => message.role === 'assistant' && message.content);
  return said?.at(-1)?.content ?? null;
}

/** The arguments of [call], or null if they aren't a JSON object. */
export function argumentsOf(call: ToolCall): Readonly<Record<string, unknown>> | null {
  try {
    const parsed: unknown = JSON.parse(call.function.arguments);
    return typeof parsed === 'object' && parsed !== null
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

/** What a review concluded, in the reviewer's words: its summary, or the changes it asked for. */
export function verdictOf(job: Job): string | null {
  for (const message of job.messages) {
    for (const call of message.tool_calls ?? []) {
      if (call.function.name === 'approve' || call.function.name === 'request_changes') {
        const args = argumentsOf(call);
        const text = args?.['summary'] ?? args?.['feedback'];
        return typeof text === 'string' ? text : call.function.arguments;
      }
    }
  }
  return null;
}

/** What a tool's call acts on, in a few words: its command, path or repository. */
export function subjectOf(call: ToolCall): string {
  const args = argumentsOf(call);
  if (args === null) {
    return call.function.arguments;
  }
  const subject = args['command'] ?? args['path'] ?? args['repository'] ?? args['title'];
  return typeof subject === 'string' ? subject : '';
}

/** How many tools the agent called in [job]. */
export const stepsOf = (job: Job) =>
  job.messages.reduce((count, message) => count + (message.tool_calls?.length ?? 0), 0);
