/** A message of a conversation, as the service's chat API takes it. */
export type Message = { readonly role: 'user' | 'assistant'; readonly content: string };

export type Conversation = {
  readonly id: string;
  readonly title: string;
  readonly messages: readonly Message[];
  /** When it last changed, in milliseconds since the epoch. */
  readonly updatedAt: number;
};

/** Where this browser keeps its conversations: the service keeps none. */
const storageKey = 'codefarm.conversations';

const titleLength = 60;

/** The conversations this browser keeps, the most recent first. */
export function loadConversations(): Conversation[] {
  try {
    const stored: unknown = JSON.parse(localStorage.getItem(storageKey) ?? '[]');
    return Array.isArray(stored) ? (stored as Conversation[]) : [];
  } catch {
    // Unreadable, e.g. written by hand: start afresh rather than not at all
    return [];
  }
}

export function saveConversations(conversations: readonly Conversation[]) {
  localStorage.setItem(storageKey, JSON.stringify(conversations));
}

/** A conversation that starts with a question, named after it. */
export function startConversation(question: string): Conversation {
  const firstLine = question.trim().split('\n')[0] ?? '';

  return {
    id: crypto.randomUUID(),
    title: firstLine.length > titleLength ? `${firstLine.slice(0, titleLength)}…` : firstLine,
    messages: [],
    updatedAt: Date.now(),
  };
}
