/**
 * Calls a method of the service's RPC API, at `/api/<method>`, by `POST`, with its arguments as a
 * JSON body.
 */
async function call<Response>(
  method: string,
  request: unknown,
  signal?: AbortSignal,
): Promise<Response> {
  const response = await fetch(`/api/${method}`, {
    method: 'POST',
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
  return call('sayHello', { name }, signal);
}
