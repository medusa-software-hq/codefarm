import { useEffect, useState } from 'react';

type Greeting =
  | { readonly state: 'loading' }
  | { readonly state: 'loaded'; readonly text: string }
  | { readonly state: 'failed'; readonly status: number };

type Answer =
  | { readonly state: 'none' }
  | { readonly state: 'asking' }
  | { readonly state: 'answered'; readonly text: string }
  | { readonly state: 'failed'; readonly message: string };

/** Greets whoever signed in, and answers one question at a time with the service's model. */
export function App() {
  return (
    <main style={{ maxWidth: '48rem', margin: '2rem auto', fontFamily: 'system-ui, sans-serif' }}>
      <Greeting />
      <Ask />
    </main>
  );
}

function Greeting() {
  const [greeting, setGreeting] = useState<Greeting>({ state: 'loading' });

  useEffect(() => {
    void (async () => {
      const response = await fetch('/api/hello');

      setGreeting(
        response.ok
          ? { state: 'loaded', text: await response.text() }
          : { state: 'failed', status: response.status },
      );
    })();
  }, []);

  switch (greeting.state) {
    case 'loading':
      return <p>Loading…</p>;
    case 'loaded':
      return <h1>{greeting.text}</h1>;
    case 'failed':
      return <p>The greeting failed with {greeting.status}.</p>;
  }
}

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

function Ask() {
  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState<Answer>({ state: 'none' });

  const ask = async () => {
    setAnswer({ state: 'asking' });

    try {
      const response = await fetch('/api/ask', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ question }),
      });

      setAnswer(
        response.ok
          ? { state: 'answered', text: ((await response.json()) as { answer: string }).answer }
          : { state: 'failed', message: await errorOf(response) },
      );
    } catch (error) {
      setAnswer({ state: 'failed', message: String(error) });
    }
  };

  return (
    <section>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void ask();
        }}
      >
        <textarea
          value={question}
          onChange={(event) => setQuestion(event.target.value)}
          placeholder="Ask anything"
          rows={4}
          style={{ width: '100%', boxSizing: 'border-box' }}
        />
        <button type="submit" disabled={answer.state === 'asking' || question.trim() === ''}>
          Ask
        </button>
      </form>
      {answer.state === 'asking' && <p>Thinking…</p>}
      {answer.state === 'answered' && <p style={{ whiteSpace: 'pre-wrap' }}>{answer.text}</p>}
      {answer.state === 'failed' && <p>{answer.message}</p>}
    </section>
  );
}
