import { useState } from 'react';
import { type Cycle, type ListedRepository, addTask, setDependencies } from '../api.ts';

export type Fields = {
  readonly title: string;
  readonly description: string;
  readonly repositories: readonly string[];
  readonly aiReview: boolean;
  readonly humanReview: boolean;
  readonly dependsOn: readonly string[];
};

const toggle = (list: readonly string[], value: string) =>
  list.includes(value) ? list.filter((item) => item !== value) : [...list, value];

/** A task's fields: what to do first, then where, after what, and how it's reviewed. */
export function TaskFields({
  fields,
  onChange,
  repositories,
  cycle,
  self,
  autoFocus = false,
}: {
  readonly fields: Fields;
  readonly onChange: (fields: Fields) => void;
  readonly repositories: readonly ListedRepository[];
  readonly cycle: Cycle;
  readonly self?: string;
  readonly autoFocus?: boolean;
}) {
  const others = cycle.tasks.filter((task) => task.id !== self);
  return (
    <div className="v2-fields">
      <label className="v2-field">
        <span>What should the agent do?</span>
        <textarea
          autoFocus={autoFocus}
          rows={6}
          placeholder="Describe the change as you would to a colleague: what, why, and how you'll know it's done."
          value={fields.description}
          onChange={(event) => onChange({ ...fields, description: event.target.value })}
        />
      </label>
      <label className="v2-field">
        <span>
          Title <span className="v2-muted">· optional, the first line otherwise</span>
        </span>
        <input
          value={fields.title}
          placeholder={fields.description.split('\n')[0]?.slice(0, 60) ?? ''}
          onChange={(event) => onChange({ ...fields, title: event.target.value })}
        />
      </label>
      <div className="v2-field">
        <span>Repositories</span>
        <div className="v2-pills">
          {repositories.map(({ name }) => (
            <button
              key={name}
              type="button"
              className={`v2-pill${fields.repositories.includes(name) ? ' on' : ''}`}
              onClick={() =>
                onChange({ ...fields, repositories: toggle(fields.repositories, name) })
              }
            >
              {name}
            </button>
          ))}
        </div>
      </div>
      {others.length > 0 && (
        <div className="v2-field">
          <span>
            Starts after <span className="v2-muted">· builds on their published work</span>
          </span>
          <div className="v2-pills">
            {others.map((task) => (
              <button
                key={task.id}
                type="button"
                className={`v2-pill${fields.dependsOn.includes(task.id) ? ' on' : ''}`}
                onClick={() =>
                  onChange({ ...fields, dependsOn: toggle(fields.dependsOn, task.id) })
                }
              >
                {task.title}
              </button>
            ))}
          </div>
        </div>
      )}
      <div className="v2-field">
        <span>Before publishing</span>
        <label className="v2-check">
          <input
            type="checkbox"
            checked={fields.aiReview}
            onChange={(event) => onChange({ ...fields, aiReview: event.target.checked })}
          />
          An AI reviews the work
        </label>
        <label className="v2-check">
          <input
            type="checkbox"
            checked={fields.humanReview}
            onChange={(event) => onChange({ ...fields, humanReview: event.target.checked })}
          />
          I review it
        </label>
      </div>
    </div>
  );
}

/** Writing a new task, in a dialog over the cycle. */
export function NewTask({
  cycle,
  repositories,
  onClose,
  onCreated,
  onError,
}: {
  readonly cycle: Cycle;
  readonly repositories: readonly ListedRepository[];
  readonly onClose: () => void;
  readonly onCreated: (id: string) => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const [fields, setFields] = useState<Fields>({
    title: '',
    description: '',
    repositories: repositories.length === 1 ? [repositories[0]!.name] : [],
    aiReview: true,
    humanReview: true,
    dependsOn: [],
  });
  const ready = fields.description.trim() !== '' && fields.repositories.length > 0;
  const create = async () => {
    try {
      const id = await addTask(cycle.id, fields);
      if (fields.dependsOn.length > 0) {
        await setDependencies(id, fields.dependsOn);
      }
      await onCreated(id);
    } catch (error) {
      onError(error);
    }
  };
  return (
    <div className="v2-modal-backdrop" onClick={onClose}>
      <div
        className="v2-modal"
        role="dialog"
        onClick={(event) => event.stopPropagation()}
        onKeyDown={(event) => {
          if (event.key === 'Escape') {
            onClose();
          }
          if (event.key === 'Enter' && (event.metaKey || event.ctrlKey) && ready) {
            void create();
          }
        }}
      >
        <h2>New task in cycle {cycle.number}</h2>
        <TaskFields
          fields={fields}
          onChange={setFields}
          repositories={repositories}
          cycle={cycle}
          autoFocus
        />
        <div className="v2-next-actions">
          <span className="v2-muted">⌘↵ to add</span>
          <span className="v2-spacer" />
          <button onClick={onClose}>Cancel</button>
          <button className="primary" disabled={!ready} onClick={() => void create()}>
            Add task
          </button>
        </div>
      </div>
    </div>
  );
}
