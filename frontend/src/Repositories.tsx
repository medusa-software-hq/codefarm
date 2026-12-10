import { useState } from 'react';
import type { ListedRepository } from './api.ts';

/**
 * The repositories tasks may work on, as `owner/name` on GitHub, which Codefarm's GitHub token
 * reaches: the person lists them here, and each task picks the ones it works on.
 */
export function Repositories({
  repositories,
  onAdd,
  onRemove,
}: {
  readonly repositories: readonly ListedRepository[];
  readonly onAdd: (name: string) => Promise<boolean>;
  readonly onRemove: (name: string) => void;
}) {
  const [name, setName] = useState('');

  return (
    <section className="editor">
      <h1>Repositories</h1>
      <p className="muted hint">
        The repositories on GitHub that tasks may work on. Each task picks some of them, and its
        work is published as a pull request in each.
      </p>
      {repositories.length === 0 ? (
        <p className="muted">No repositories yet.</p>
      ) : (
        <ul className="repository-list">
          {repositories.map((repository) => (
            <li key={repository.name}>
              <a href={`https://github.com/${repository.name}`} target="_blank" rel="noreferrer">
                {repository.name}
              </a>
              <button
                type="button"
                className="remove"
                aria-label={`Remove ${repository.name}`}
                title="Remove"
                onClick={() => onRemove(repository.name)}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
      <form
        className="add-repository"
        onSubmit={(event) => {
          event.preventDefault();
          const trimmed = name.trim();
          if (trimmed !== '') {
            void onAdd(trimmed).then((added) => {
              if (added) {
                setName('');
              }
            });
          }
        }}
      >
        <input
          value={name}
          onChange={(event) => setName(event.target.value)}
          placeholder="owner/name"
          aria-label="Repository to add, as owner/name"
        />
        <button type="submit" disabled={name.trim() === ''}>
          Add
        </button>
      </form>
    </section>
  );
}
