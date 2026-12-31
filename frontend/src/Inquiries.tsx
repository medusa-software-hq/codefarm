import { useCallback, useEffect, useState } from 'react';
import { askInquiry, type Inquiry, type InquiryState, listInquiries } from './api.ts';

const pollIntervalMillis = 2_000;

function isFinished({ state }: Inquiry): boolean {
  return state.type === 'answered' || state.type === 'failed';
}

function describeState(state: InquiryState): string {
  switch (state.type) {
    case 'waiting':
      return 'Waiting for a worker';
    case 'inProgress':
      return 'Being answered…';
    case 'answered':
      return state.answer;
    case 'failed':
      return `Failed: ${state.failure}`;
  }
}

/**
 * Asks inquiries and shows their answers. It polls while any is unfinished, as the API can't tell
 * it yet when that changes.
 */
export function Inquiries() {
  const [inquiries, setInquiries] = useState<readonly Inquiry[]>();
  const [question, setQuestion] = useState('');
  const [errorMessage, setErrorMessage] = useState<string>();

  const refresh = useCallback(async (signal?: AbortSignal) => {
    try {
      setInquiries((await listInquiries(signal)).inquiries);
      setErrorMessage(undefined);
    } catch (error) {
      if (signal?.aborted !== true) {
        setErrorMessage(`Couldn't list the inquiries: ${String(error)}`);
      }
    }
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    void refresh(controller.signal);
    return () => {
      controller.abort();
    };
  }, [refresh]);

  const isPolling = inquiries?.some((inquiry) => !isFinished(inquiry)) ?? false;

  useEffect(() => {
    if (!isPolling) {
      return undefined;
    }
    const controller = new AbortController();
    const interval = setInterval(() => {
      void refresh(controller.signal);
    }, pollIntervalMillis);
    return () => {
      clearInterval(interval);
      controller.abort();
    };
  }, [isPolling, refresh]);

  async function ask() {
    try {
      await askInquiry(question.trim());
      setQuestion('');
    } catch (error) {
      setErrorMessage(`Couldn't ask: ${String(error)}`);
      return;
    }
    await refresh();
  }

  return (
    <section>
      <h2>Inquiries</h2>

      <form
        onSubmit={(event) => {
          event.preventDefault();
          void ask();
        }}
      >
        <input
          aria-label="Question"
          placeholder="What's the weather in Paris?"
          size={50}
          value={question}
          onChange={(event) => {
            setQuestion(event.target.value);
          }}
        />{' '}
        <button type="submit" disabled={question.trim() === ''}>
          Ask
        </button>
      </form>

      {errorMessage !== undefined && <p role="alert">{errorMessage}</p>}
      {inquiries?.length === 0 && <p>Nothing was asked yet.</p>}

      <ul>
        {inquiries?.map((inquiry) => (
          <li key={inquiry.id}>
            <strong>{inquiry.question}</strong>
            <br />
            {describeState(inquiry.state)}
            {inquiry.tryCount > 1 && ` (try ${inquiry.tryCount})`}
          </li>
        ))}
      </ul>
    </section>
  );
}
