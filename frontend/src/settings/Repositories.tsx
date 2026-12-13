import './Settings.css';
import { useState } from 'react';
import { type ListedRepository, addRepository, removeRepository } from '../api.ts';
import { SkeletonLines } from '../ui/Skeleton.tsx';
import { Action } from '../ui/Tip.tsx';

/** A repository's name on GitHub, `owner/name`, as the service checks it. */
const repositoryName = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

/** What's wrong with listing [name] next to [listed], or null if nothing is. */
function problemOf(name: string, listed: readonly ListedRepository[]): string | null {
  if (name === '') {
    return 'Name the repository';
  }
  if (!repositoryName.test(name) || name.endsWith('/.') || name.endsWith('/..')) {
    return 'Name it as owner/name';
  }
  if (listed.some((repository) => repository.name.toLowerCase() === name.toLowerCase())) {
    return 'It’s listed already';
  }
  return null;
}

/**
 * The GitHub repositories tasks can work on: one list for everyone. Adding checks the name as it's
 * typed; removing is disabled while an unpublished task works on the repository.
 */
export function RepositoriesPage({
  repositories,
  onChanged,
  act,
}: {
  /** The repositories, or null while they're first read. */
  readonly repositories: readonly ListedRepository[] | null;
  readonly onChanged: () => Promise<void>;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [name, setName] = useState('');
  const trimmed = name.trim();
  const problem = problemOf(trimmed, repositories ?? []);

  return (
    <div className="settings">
      <header className="page-header">
        <h1>Repositories</h1>
      </header>
      <p className="muted">
        The GitHub repositories tasks can work on. Codefarm reaches them with one token, so this
        list is shared by everyone.
      </p>
      <form
        className="settings-form"
        onSubmit={(event) => {
          event.preventDefault();
          if (problem === null) {
            void act(async () => {
              await addRepository(trimmed);
              setName('');
              await onChanged();
            });
          }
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
        {trimmed !== '' && problem !== null && (
          <span className="muted settings-hint">{problem}</span>
        )}
      </form>
      {repositories === null ? (
        <SkeletonLines lines={3} />
      ) : repositories.length === 0 ? (
        <p className="muted">No repositories yet.</p>
      ) : (
        <ul className="settings-list">
          {repositories.map((repository) => (
            <li key={repository.name}>
              <span>{repository.name}</span>
              <Action
                blocked={
                  repository.inUse
                    ? 'A task that wasn’t published works on it. Remove it once that task is published, or takes it off.'
                    : null
                }
                onClick={() =>
                  void act(async () => {
                    await removeRepository(repository.name);
                    await onChanged();
                  })
                }
              >
                Remove
              </Action>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
