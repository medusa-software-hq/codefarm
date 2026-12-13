import './Settings.css';
import { useCallback, useEffect, useState } from 'react';
import { type ApiKey, createApiKey, getApiKeys, revokeApiKey } from '../api.ts';
import { SkeletonLines } from '../ui/Skeleton.tsx';

const date = (iso: string) => new Date(iso).toLocaleDateString([], { dateStyle: 'medium' });

/**
 * The person's API keys, which programs call the API with, acting as them: making one shows it
 * once, to copy; revoking one stops it working.
 */
export function ApiKeysPage({
  onError,
  act,
}: {
  readonly onError: (error: unknown) => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [keys, setKeys] = useState<readonly ApiKey[] | null>(null);
  const [name, setName] = useState('');
  const [made, setMade] = useState<string | null>(null);
  const reload = useCallback(async () => {
    try {
      setKeys(await getApiKeys());
    } catch (error) {
      onError(error);
    }
  }, [onError]);
  useEffect(() => void reload(), [reload]);

  return (
    <div className="settings">
      <header className="page-header">
        <h1>API keys</h1>
      </header>
      <p className="muted">
        Programs call the API with a key, acting as you. A key is shown once, as it’s made.
      </p>
      <form
        className="settings-form"
        onSubmit={(event) => {
          event.preventDefault();
          void act(async () => {
            setMade(await createApiKey(name.trim()));
            setName('');
            await reload();
          });
        }}
      >
        <input
          placeholder="What it’s for"
          value={name}
          onChange={(event) => setName(event.target.value)}
        />
        <button className="primary" disabled={name.trim() === ''}>
          Make a key
        </button>
      </form>
      {made !== null && (
        <div className="settings-secret">
          <strong>Copy it now: it won’t be shown again</strong>
          <code>{made}</code>
          <div className="settings-secret-actions">
            <button onClick={() => void navigator.clipboard.writeText(made)}>Copy</button>
            <button onClick={() => setMade(null)}>Done</button>
          </div>
        </div>
      )}
      {keys === null ? (
        <SkeletonLines lines={3} />
      ) : keys.length === 0 ? (
        <p className="muted">No keys yet.</p>
      ) : (
        <ul className="settings-list">
          {keys.map((key) => (
            <li key={key.id}>
              <span>
                {key.name} <code className="muted">{key.prefix}…</code>
              </span>
              <span className="spacer" />
              <span className="muted">
                Made {date(key.createdAt)} ·{' '}
                {key.lastUsedAt === null ? 'never used' : `last used ${date(key.lastUsedAt)}`}
              </span>
              <button
                onClick={() =>
                  void act(async () => {
                    await revokeApiKey(key.id);
                    await reload();
                  })
                }
              >
                Revoke
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
