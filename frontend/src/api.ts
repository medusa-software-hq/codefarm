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

/** How far an inquiry got. */
export type InquiryState =
  | { readonly type: 'waiting' }
  | { readonly type: 'inProgress' }
  | { readonly type: 'answered'; readonly answer: string }
  | { readonly type: 'failed'; readonly failure: string };

/** A question for the language model, which a worker answers. */
export interface Inquiry {
  readonly id: string;
  readonly question: string;
  /** In ISO 8601. */
  readonly askedAt: string;
  readonly state: InquiryState;
  /** How many times a worker started answering it. */
  readonly tryCount: number;
}

export interface AskInquiryResponse {
  readonly inquiryId: string;
}

export function askInquiry(question: string, signal?: AbortSignal): Promise<AskInquiryResponse> {
  return call('askInquiry', { question }, signal);
}

export interface ListInquiriesResponse {
  readonly inquiries: readonly Inquiry[];
}

/** The latest inquiries, newest first. */
export function listInquiries(signal?: AbortSignal): Promise<ListInquiriesResponse> {
  return call('listInquiries', {}, signal);
}
