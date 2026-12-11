import { useCallback, useEffect, useState } from 'react';
import { type ApiKey, createApiKey, getApiKeys, revokeApiKey } from './api.ts';

/**
 * Where programs call the API: the environment's `api.` host, in place of its `app.` one, where
 * the paths are the frontend's without `/api`; locally, the service's port for keys.
 */
function apiBaseUrl(): string {
  const { host } = window.location;
  return host.startsWith('app.')
    ? `https://api.${host.slice('app.'.length)}`
    : 'http://localhost:8082/impl/api';
}

const formatTime = (time: string) => new Date(time).toLocaleString();

/**
 * The person's API keys, which programs call the API with, each acting as them. A key is shown
 * once, as it's made: only its first characters are kept to list it by.
 */
export function ApiKeys({ onFailure }: { readonly onFailure: (message: string) => void }) {
  const [keys, setKeys] = useState<readonly ApiKey[]>([]);
  const [name, setName] = useState('');
  const [made, setMade] = useState<string | null>(null);

  const attempt = useCallback(
    async (action: () => Promise<unknown>) => {
      try {
        await action();
        return true;
      } catch (error) {
        onFailure(error instanceof Error ? error.message : String(error));
        return false;
      } finally {
        try {
          setKeys(await getApiKeys());
        } catch {
          // The failure above, or the next read, says what's wrong
        }
      }
    },
    [onFailure],
  );

  useEffect(() => {
    void attempt(async () => undefined);
  }, [attempt]);

  const baseUrl = apiBaseUrl();

  return (
    <section className="editor">
      <h1>API keys</h1>
      <p className="muted hint">
        Programs call the API at <code>{baseUrl}</code>, sending a key as{' '}
        <code>Authorization: Bearer cf_…</code>. A key acts as you, so keep it secret, and revoke it
        once it’s not needed.
      </p>
      {made !== null && (
        <div className="new-api-key" role="status">
          <p className="hint">Copy the key now: it’s not shown again.</p>
          <code>{made}</code>
          <div className="editor-actions">
            <button type="button" onClick={() => void navigator.clipboard.writeText(made)}>
              Copy
            </button>
            <button type="button" onClick={() => setMade(null)}>
              Done
            </button>
          </div>
        </div>
      )}
      {keys.length === 0 ? (
        <p className="muted">No keys yet.</p>
      ) : (
        <ul className="api-key-list">
          {keys.map((key) => (
            <li key={key.id}>
              <span>
                {key.name}
                <small className="muted">
                  <code>{key.prefix}…</code> · made {formatTime(key.createdAt)} ·{' '}
                  {key.lastUsedAt === null ? 'never used' : `used ${formatTime(key.lastUsedAt)}`}
                </small>
              </span>
              <button
                type="button"
                className="remove"
                aria-label={`Revoke ${key.name}`}
                title="Revoke"
                onClick={() => void attempt(() => revokeApiKey(key.id))}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
      <form
        className="add-api-key"
        onSubmit={(event) => {
          event.preventDefault();
          const trimmed = name.trim();
          if (trimmed !== '') {
            void attempt(async () => {
              setMade(await createApiKey(trimmed));
              setName('');
            });
          }
        }}
      >
        <input
          value={name}
          onChange={(event) => setName(event.target.value)}
          placeholder="What it’s for"
          aria-label="Name of the key to make"
        />
        <button type="submit" disabled={name.trim() === ''}>
          Make key
        </button>
      </form>
    </section>
  );
}
