import type { Message } from './conversations.ts';

/** One line of the service's streamed answer. */
type ChatEvent = { readonly delta?: string; readonly done?: boolean; readonly error?: string };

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

/**
 * Continues a conversation with the service's model, yielding pieces of its answer as they're
 * written. Throws if the answer fails or breaks off.
 */
export async function* chat(
  messages: readonly Message[],
  signal: AbortSignal,
): AsyncGenerator<string> {
  const response = await fetch('/api/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ messages }),
    signal,
  });

  if (!response.ok || response.body === null) {
    throw new Error(await errorOf(response));
  }

  const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffered = '';

  for (;;) {
    const { done, value } = await reader.read();
    if (done) {
      break;
    }

    buffered += value;
    const lines = buffered.split('\n');
    buffered = lines.pop() ?? '';

    for (const line of lines) {
      if (line.trim() === '') {
        continue;
      }

      const event = JSON.parse(line) as ChatEvent;
      if (event.error !== undefined) {
        throw new Error(event.error);
      }
      if (event.done === true) {
        return;
      }
      if (event.delta !== undefined) {
        yield event.delta;
      }
    }
  }

  throw new Error('The answer was cut off on the way.');
}
