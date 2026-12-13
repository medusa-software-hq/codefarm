import { useEffect, useState } from 'react';

/** What the service answers at `/api/hello`. */
interface Hello {
  readonly message: string;
}

/** Shows the service's greeting, to show the frontend reaches it. */
export function App() {
  const [message, setMessage] = useState<string>('…');

  useEffect(() => {
    const controller = new AbortController();

    fetch('/api/hello', { signal: controller.signal })
      .then(async (response) => {
        if (!response.ok) {
          throw new Error(`The service answered ${response.status}`);
        }
        const hello = (await response.json()) as Hello;
        setMessage(hello.message);
      })
      .catch((error: unknown) => {
        if (!controller.signal.aborted) {
          setMessage(`Couldn't reach the service: ${String(error)}`);
        }
      });

    return () => {
      controller.abort();
    };
  }, []);

  return (
    <main>
      <h1>Codefarm</h1>
      <p>{message}</p>
    </main>
  );
}
