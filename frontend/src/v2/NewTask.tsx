import { useState } from 'react';
import {
  type Cycle,
  type ListedRepository,
  type Task,
  addTask,
  deleteTask,
  editTask,
  setDependencies,
  maxTaskRepositories,
} from '../api.ts';
import { Markdown } from './Markdown.tsx';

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

/** A task's fields: what to do, in Markdown, then where, after what, and how it's reviewed. */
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
  const [preview, setPreview] = useState(false);
  const others = cycle.tasks.filter((task) => task.id !== self);
  return (
    <div className="v2-fields">
      <label className="v2-field">
        <span>Title</span>
        <input
          value={fields.title}
          placeholder={
            fields.description
              .split('\n')[0]
              ?.replace(/^#+\s*/, '')
              .slice(0, 60) || 'The first line, if left blank'
          }
          onChange={(event) => onChange({ ...fields, title: event.target.value })}
        />
      </label>
      <div className="v2-field">
        <div className="v2-field-head">
          <span>What should the agent do?</span>
          <div className="v2-segmented small">
            <button
              type="button"
              className={preview ? '' : 'active'}
              onClick={() => setPreview(false)}
            >
              Write
            </button>
            <button
              type="button"
              className={preview ? 'active' : ''}
              onClick={() => setPreview(true)}
            >
              Preview
            </button>
          </div>
        </div>
        {preview ? (
          <div className="v2-md-preview">
            {fields.description.trim() ? (
              <Markdown text={fields.description} />
            ) : (
              <span className="v2-muted">Nothing yet</span>
            )}
          </div>
        ) : (
          <textarea
            autoFocus={autoFocus}
            rows={14}
            className="v2-mono"
            placeholder={
              'Markdown. Describe the change as you would to a colleague:\n\n## Goal\n…\n\n## Done when\n- …'
            }
            value={fields.description}
            onChange={(event) => onChange({ ...fields, description: event.target.value })}
          />
        )}
      </div>
      <div className="v2-field">
        <span>Repositories</span>
        <div className="v2-pills">
          {repositories.map(({ name }) => (
            <button
              key={name}
              type="button"
              disabled={
                !fields.repositories.includes(name) &&
                fields.repositories.length >= maxTaskRepositories
              }
              title={
                fields.repositories.length >= maxTaskRepositories
                  ? `A task works on at most ${maxTaskRepositories} repositories`
                  : undefined
              }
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

export const fieldsOf = (task: Task): Fields => ({
  title: task.title,
  description: task.description,
  repositories: task.repositories.map(({ name }) => name),
  aiReview: task.aiReview,
  humanReview: task.humanReview,
  dependsOn: task.dependsOn.map(({ id }) => id),
});

/**
 * The one dialog a task's definition is written in: adding a task to a cycle, or editing a draft
 * one, wherever it's opened from.
 */
export function TaskDialog({
  cycle,
  task,
  repositories,
  onClose,
  onSaved,
  onDeleted,
  onError,
}: {
  readonly cycle: Cycle;
  /** The task edited, or none to add one. */
  readonly task?: Task;
  readonly repositories: readonly ListedRepository[];
  readonly onClose: () => void;
  readonly onSaved: (id: string) => Promise<void>;
  readonly onDeleted?: () => Promise<void>;
  readonly onError: (error: unknown) => void;
}) {
  const initial: Fields =
    task === undefined
      ? {
          title: '',
          description: '',
          repositories: repositories.length === 1 ? [repositories[0]!.name] : [],
          aiReview: true,
          humanReview: true,
          dependsOn: [],
        }
      : fieldsOf(task);
  const [fields, setFields] = useState<Fields>(initial);
  const dirty = JSON.stringify(fields) !== JSON.stringify(initial);
  const ready =
    fields.description.trim() !== '' &&
    fields.repositories.length > 0 &&
    (task === undefined || dirty);

  const save = async () => {
    try {
      let id = task?.id;
      if (id === undefined) {
        id = await addTask(cycle.id, fields);
      } else {
        await editTask(id, fields);
      }
      if (task !== undefined || fields.dependsOn.length > 0) {
        await setDependencies(id, fields.dependsOn);
      }
      await onSaved(id);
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
            void save();
          }
        }}
      >
        <h2>{task === undefined ? `New task in cycle ${cycle.number}` : `Edit task`}</h2>
        <TaskFields
          fields={fields}
          onChange={setFields}
          repositories={repositories}
          cycle={cycle}
          {...(task === undefined ? {} : { self: task.id })}
          autoFocus
        />
        <div className="v2-next-actions">
          {task !== undefined && onDeleted !== undefined && (
            <button
              className="danger"
              onClick={() => void deleteTask(task.id).then(onDeleted, onError)}
            >
              Delete task
            </button>
          )}
          <span className="v2-spacer" />
          <span className="v2-muted">⌘↵ to save</span>
          <button onClick={onClose}>Cancel</button>
          <button className="primary" disabled={!ready} onClick={() => void save()}>
            {task === undefined ? 'Add task' : 'Save changes'}
          </button>
        </div>
      </div>
    </div>
  );
}

/** Writing a new task, in the dialog over the cycle. */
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
  return (
    <TaskDialog
      cycle={cycle}
      repositories={repositories}
      onClose={onClose}
      onSaved={onCreated}
      onError={onError}
    />
  );
}
