import { useEffect, useState } from 'react';
import { sayHello } from './api.ts';
import { Inquiries } from './Inquiries.tsx';

/** Shows the service's greeting, to show the frontend reaches it. */
export function App() {
  const [message, setMessage] = useState<string>('…');

  useEffect(() => {
    const controller = new AbortController();

    sayHello('world', controller.signal)
      .then(({ message }) => {
        setMessage(message);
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
      <Inquiries />
    </main>
  );
}
