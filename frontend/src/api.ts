/**
 * Calls a method of the service's RPC API, at `/api/<method>`, with its arguments as a JSON body:
 * by `QUERY` if it only reads, or by `POST` if it changes anything.
 */
async function call<Response>(
  verb: 'QUERY' | 'POST',
  method: string,
  request: unknown,
  signal?: AbortSignal,
): Promise<Response> {
  const response = await fetch(`/api/${method}`, {
    method: verb,
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(request),
    ...(signal === undefined ? {} : { signal }),
  });

  if (!response.ok) {
    throw new Error(`${method} answered ${response.status}`);
  }

  return (await response.json()) as Response;
}

export interface SayHelloResponse {
  readonly message: string;
}

export function sayHello(name: string, signal?: AbortSignal): Promise<SayHelloResponse> {
  return call('QUERY', 'sayHello', { name }, signal);
}
