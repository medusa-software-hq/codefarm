import { useState } from 'react';
import type { ListedRepository, Task, TaskForm, TaskNode } from './api.ts';
import { Log } from './TaskRun.tsx';

const emptyForm: TaskForm = {
  title: '',
  description: '',
  repositories: [],
  aiReview: false,
  humanReview: false,
};

const sameForm = (a: TaskForm, b: TaskForm) =>
  a.title === b.title &&
  a.description === b.description &&
  a.aiReview === b.aiReview &&
  a.humanReview === b.humanReview &&
  a.repositories.length === b.repositories.length &&
  a.repositories.every((name, index) => name === b.repositories[index]);

const formOf = (task: Task): TaskForm => ({
  title: task.title,
  description: task.description,
  repositories: task.repositories.map((repository) => repository.name),
  aiReview: task.aiReview,
  humanReview: task.humanReview,
});

/**
 * A draft task of the cycle being edited, or a new one if [task] is null: what it's to do, the
 * repositories it works on, picked from those listed, the reviews its work goes through, and the
 * tasks it depends on, which the graph's edges show too.
 */
export function TaskEditor({
  task,
  tasks,
  repositories,
  onSave,
  onDelete,
  onDependOn,
  onDropDependency,
}: {
  readonly task: Task | null;
  /** The cycle's tasks, which it may depend on. */
  readonly tasks: readonly TaskNode[];
  /** The repositories listed, which it may work on. */
  readonly repositories: readonly ListedRepository[];
  readonly onSave: (form: TaskForm) => void;
  readonly onDelete: () => void;
  readonly onDependOn: (id: string) => void;
  readonly onDropDependency: (id: string) => void;
}) {
  const [form, setForm] = useState(task === null ? emptyForm : formOf(task));
  const saved = task === null ? emptyForm : formOf(task);
  const changed = !sameForm(form, saved);
  const ready = form.description.trim() !== '' && form.repositories.length > 0;
  const set = <K extends keyof TaskForm>(key: K, value: TaskForm[K]) =>
    setForm((current) => ({ ...current, [key]: value }));

  const choices = repositories.map((repository) => repository.name);

  const dependsOn = task?.dependsOn.map((link) => link.id) ?? [];
  const candidates = tasks.filter((node) => node.id !== task?.id && !dependsOn.includes(node.id));

  return (
    <form
      className="editor"
      onSubmit={(event) => {
        event.preventDefault();
        if (ready) {
          onSave({ ...form, title: form.title.trim(), description: form.description.trim() });
        }
      }}
    >
      <h1>{task === null ? 'New task' : 'Edit task'}</h1>
      <label className="field">
        Title
        <input
          value={form.title}
          onChange={(event) => set('title', event.target.value)}
          placeholder="Named after its description’s first line if left blank"
        />
      </label>
      <label className="field">
        Description
        <textarea
          autoFocus={task === null}
          value={form.description}
          onChange={(event) => set('description', event.target.value)}
          rows={10}
          placeholder="Fix the flaky login test"
        />
      </label>
      <fieldset className="repositories-picker">
        <legend>Repositories</legend>
        {choices.length === 0 ? (
          <p className="muted hint">List the repositories tasks may work on first.</p>
        ) : (
          choices.map((name) => (
            <label key={name}>
              <input
                type="checkbox"
                checked={form.repositories.includes(name)}
                onChange={(event) =>
                  set(
                    'repositories',
                    event.target.checked
                      ? [...form.repositories, name]
                      : form.repositories.filter((picked) => picked !== name),
                  )
                }
              />{' '}
              {name}
            </label>
          ))
        )}
        <p className="muted hint">
          Its work is published as a pull request in each, after the reviews you choose.
        </p>
      </fieldset>
      <div className="options">
        <label>
          <input
            type="checkbox"
            checked={form.aiReview}
            onChange={(event) => set('aiReview', event.target.checked)}
          />{' '}
          Have an AI review it
        </label>
        <label>
          <input
            type="checkbox"
            checked={form.humanReview}
            onChange={(event) => set('humanReview', event.target.checked)}
          />{' '}
          Let me review it before it&apos;s published
        </label>
      </div>
      <div className="editor-actions">
        {task !== null && (
          <button type="button" className="danger" onClick={onDelete}>
            Delete task
          </button>
        )}
        <button type="submit" disabled={!changed || !ready}>
          {task === null ? 'Add task' : 'Save'}
        </button>
      </div>
      {task !== null && (
        <section className="dependencies">
          <h2>Depends on</h2>
          <p className="muted hint">
            It starts once these are published, building on their work. Drag from a task&apos;s
            right edge to another task to connect them in the graph.
          </p>
          <ul>
            {task.dependsOn.map((link) => (
              <li key={link.id}>
                {link.title}
                <button
                  type="button"
                  className="remove"
                  aria-label={`Stop depending on “${link.title}”`}
                  title="Remove"
                  onClick={() => onDropDependency(link.id)}
                >
                  ×
                </button>
              </li>
            ))}
          </ul>
          {candidates.length > 0 && (
            <select
              value=""
              aria-label="Add a task it depends on"
              onChange={(event) => onDependOn(event.target.value)}
            >
              <option value="">Add a task it depends on…</option>
              {candidates.map((node) => (
                <option key={node.id} value={node.id}>
                  {node.title}
                </option>
              ))}
            </select>
          )}
        </section>
      )}
      {task !== null && task.jobs.length > 0 && (
        <details className="earlier-run">
          <summary>Its run so far, which it carries on from when the cycle runs again</summary>
          <Log jobs={task.jobs} follow={false} />
        </details>
      )}
    </form>
  );
}
