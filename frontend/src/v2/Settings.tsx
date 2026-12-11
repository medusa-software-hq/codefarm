import { useEffect, useState } from 'react';
import {
  type ApiKey,
  type ListedRepository,
  addRepository,
  createApiKey,
  getApiKeys,
  getRepositories,
  removeRepository,
  revokeApiKey,
} from '../api.ts';
import { Tip } from './Tip.tsx';

export function RepositoriesPage({ onError }: { readonly onError: (error: unknown) => void }) {
  const [list, setList] = useState<readonly ListedRepository[]>([]);
  const [name, setName] = useState('');
  const reload = () => void getRepositories().then(setList, onError);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(reload, []);
  const trimmed = name.trim();
  const problem =
    trimmed === ''
      ? 'Name the repository'
      : !/^[\w.-]+\/[\w.-]+$/.test(trimmed)
        ? 'Name it as owner/name'
        : list.some((repository) => repository.name === trimmed)
          ? 'It’s listed already'
          : null;
  const add = async () => {
    try {
      await addRepository(name);
      setName('');
      reload();
    } catch (error) {
      onError(error);
    }
  };
  return (
    <div className="v2-settings">
      <h1>Repositories</h1>
      <p className="v2-muted">
        The GitHub repositories tasks can work on. Codefarm reaches them with one token, so this
        list is shared by everyone.
      </p>
      <form
        className="v2-inline-form"
        onSubmit={(event) => {
          event.preventDefault();
          void add();
        }}
      >
        <input
          placeholder="owner/name"
          value={name}
          onChange={(event) => setName(event.target.value)}
        />
        <button className="primary" disabled={problem !== null}>
          Add
        </button>
        {name.trim() !== '' && problem !== null && (
          <span className="v2-muted v2-inline-hint">{problem}</span>
        )}
      </form>
      <ul className="v2-settings-list">
        {list.map((repository) => (
          <li key={repository.name}>
            <span>{repository.name}</span>
            <Tip
              text="An unpublished task works on it. Remove it once that task is published."
              up
              align="end"
              disabled={repository.inUse !== true}
            >
              <button
                disabled={repository.inUse === true}
                onClick={() => void removeRepository(repository.name).then(reload, onError)}
              >
                Remove
              </button>
            </Tip>
          </li>
        ))}
      </ul>
    </div>
  );
}

export function ApiKeysPage({ onError }: { readonly onError: (error: unknown) => void }) {
  const [keys, setKeys] = useState<readonly ApiKey[]>([]);
  const [name, setName] = useState('');
  const [made, setMade] = useState<string | null>(null);
  const reload = () => void getApiKeys().then(setKeys, onError);
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(reload, []);
  return (
    <div className="v2-settings">
      <h1>API keys</h1>
      <p className="v2-muted">
        Programs call the API with a key, acting as you. A key is shown once, as it's made.
      </p>
      <form
        className="v2-inline-form"
        onSubmit={(event) => {
          event.preventDefault();
          void createApiKey(name).then((key) => {
            setMade(key);
            setName('');
            reload();
          }, onError);
        }}
      >
        <input
          placeholder="What it's for"
          value={name}
          onChange={(event) => setName(event.target.value)}
        />
        <button className="primary" disabled={!name.trim()}>
          Make a key
        </button>
      </form>
      {made !== null && (
        <div className="v2-next attention">
          <div className="v2-next-title">Copy it now; it won't be shown again</div>
          <code className="v2-secret">{made}</code>
          <div className="v2-next-actions">
            <button onClick={() => void navigator.clipboard.writeText(made)}>Copy</button>
            <button onClick={() => setMade(null)}>Done</button>
          </div>
        </div>
      )}
      <ul className="v2-settings-list">
        {keys.map((key) => (
          <li key={key.id}>
            <span>
              {key.name} <code className="v2-muted">{key.prefix}…</code>
            </span>
            <span className="v2-muted">
              {key.lastUsedAt === null
                ? 'never used'
                : `used ${new Date(key.lastUsedAt).toLocaleDateString()}`}
            </span>
            <button onClick={() => void revokeApiKey(key.id).then(reload, onError)}>Revoke</button>
          </li>
        ))}
      </ul>
    </div>
  );
}
