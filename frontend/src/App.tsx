import './App.css';
import { useEffect, useRef, useState } from 'react';
import { chat } from './chat.ts';
import {
  type Message,
  loadConversations,
  saveConversations,
  startConversation,
} from './conversations.ts';

/** An answer being written, which the user can stop. */
type Pending = { readonly conversationId: string; readonly controller: AbortController };

type Failure = { readonly conversationId: string; readonly message: string };

/** Chats with the service's model, keeping the conversations in this browser. */
export function App() {
  const [conversations, setConversations] = useState(loadConversations);
  const [activeId, setActiveId] = useState<string | null>(() => conversations[0]?.id ?? null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [failure, setFailure] = useState<Failure | null>(null);

  useEffect(() => {
    saveConversations(conversations);
  }, [conversations]);

  const active = conversations.find((conversation) => conversation.id === activeId) ?? null;

  const update = (id: string, change: (messages: readonly Message[]) => readonly Message[]) =>
    setConversations((all) =>
      all
        .map((conversation) =>
          conversation.id === id
            ? { ...conversation, messages: change(conversation.messages), updatedAt: Date.now() }
            : conversation,
        )
        .sort((a, b) => b.updatedAt - a.updatedAt),
    );

  /** Asks the model to answer a conversation that ends with the user's message. */
  const answer = async (conversationId: string, messages: readonly Message[]) => {
    const controller = new AbortController();
    setPending({ conversationId, controller });
    setFailure(null);
    update(conversationId, (current) => [...current, { role: 'assistant', content: '' }]);

    const appendToAnswer = (piece: string) =>
      update(conversationId, (current) => {
        const last = current.at(-1);
        return last?.role === 'assistant'
          ? [...current.slice(0, -1), { role: 'assistant', content: last.content + piece }]
          : current;
      });

    try {
      for await (const piece of chat(messages, controller.signal)) {
        appendToAnswer(piece);
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        setFailure({
          conversationId,
          message: error instanceof Error ? error.message : String(error),
        });
      }
    } finally {
      // An answer that never started isn't part of the conversation
      update(conversationId, (current) =>
        current.at(-1)?.content === '' ? current.slice(0, -1) : current,
      );
      setPending(null);
    }
  };

  const send = (text: string) => {
    const conversation = active ?? startConversation(text);
    const messages: Message[] = [...conversation.messages, { role: 'user', content: text }];

    if (active === null) {
      setConversations((all) => [{ ...conversation, messages }, ...all]);
      setActiveId(conversation.id);
    } else {
      update(conversation.id, () => messages);
    }

    void answer(conversation.id, messages);
  };

  const retry = () => {
    if (active !== null) {
      void answer(active.id, active.messages);
    }
  };

  const remove = (id: string) => {
    if (pending?.conversationId === id) {
      pending.controller.abort();
    }
    setConversations((all) => all.filter((conversation) => conversation.id !== id));
    if (activeId === id) {
      setActiveId(null);
    }
  };

  return (
    <div className="app">
      <aside className="sidebar">
        <Greeting />
        <button type="button" className="new-chat" onClick={() => setActiveId(null)}>
          New chat
        </button>
        <nav>
          {conversations.map((conversation) => (
            <div
              key={conversation.id}
              className={`conversation-link${conversation.id === activeId ? ' active' : ''}`}
            >
              <button type="button" onClick={() => setActiveId(conversation.id)}>
                {conversation.title}
              </button>
              <button
                type="button"
                className="remove"
                aria-label={`Delete “${conversation.title}”`}
                title="Delete"
                onClick={() => remove(conversation.id)}
              >
                ×
              </button>
            </div>
          ))}
        </nav>
      </aside>
      <main className="chat">
        <Messages
          messages={active?.messages ?? []}
          writing={pending !== null && pending.conversationId === activeId}
        />
        {failure !== null && failure.conversationId === activeId && (
          <p className="failure">
            {failure.message}{' '}
            {active?.messages.at(-1)?.role === 'user' && (
              <button type="button" onClick={retry}>
                Try again
              </button>
            )}
          </p>
        )}
        <Composer
          busy={pending !== null}
          onSend={send}
          onStop={() => pending?.controller.abort()}
          focusKey={activeId}
        />
      </main>
    </div>
  );
}

function Greeting() {
  const [greeting, setGreeting] = useState<string | null>(null);

  useEffect(() => {
    void (async () => {
      const response = await fetch('/api/hello');
      setGreeting(
        response.ok ? await response.text() : `The greeting failed with ${response.status}.`,
      );
    })();
  }, []);

  return <p className="greeting">{greeting ?? 'Loading…'}</p>;
}

function Messages({
  messages,
  writing,
}: {
  readonly messages: readonly Message[];
  readonly writing: boolean;
}) {
  const end = useRef<HTMLDivElement>(null);

  // Follows the answer as it's written
  useEffect(() => {
    end.current?.scrollIntoView({ block: 'end' });
  }, [messages]);

  if (messages.length === 0) {
    return (
      <div className="messages empty">
        <p>Ask anything to start a conversation.</p>
      </div>
    );
  }

  return (
    <div className="messages">
      {messages.map((message, index) => (
        <div key={index} className={`message ${message.role}`}>
          {message.content}
        </div>
      ))}
      {writing && messages.at(-1)?.role === 'user' && (
        <div className="message assistant thinking">Thinking…</div>
      )}
      <div ref={end} />
    </div>
  );
}

function Composer({
  busy,
  onSend,
  onStop,
  focusKey,
}: {
  readonly busy: boolean;
  readonly onSend: (text: string) => void;
  readonly onStop: () => void;
  readonly focusKey: string | null;
}) {
  const [text, setText] = useState('');
  const input = useRef<HTMLTextAreaElement>(null);

  useEffect(() => {
    input.current?.focus();
  }, [focusKey]);

  const submit = () => {
    if (busy || text.trim() === '') {
      return;
    }
    onSend(text.trim());
    setText('');
  };

  return (
    <form
      className="composer"
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      <textarea
        ref={input}
        value={text}
        onChange={(event) => setText(event.target.value)}
        onKeyDown={(event) => {
          // Enter sends, Shift+Enter starts a new line
          if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
            event.preventDefault();
            submit();
          }
        }}
        placeholder="Message Codefarm (Shift+Enter for a new line)"
        rows={3}
      />
      {busy ? (
        <button type="button" onClick={onStop}>
          Stop
        </button>
      ) : (
        <button type="submit" disabled={text.trim() === ''}>
          Send
        </button>
      )}
    </form>
  );
}
