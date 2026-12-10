import { useState } from 'react';
import type { Task, TaskForm, TaskNode } from './api.ts';
import { Log } from './TaskRun.tsx';

const emptyForm: TaskForm = { title: '', description: '', aiReview: false, humanReview: false };

const formOf = (task: Task): TaskForm => ({
  title: task.title,
  description: task.description,
  aiReview: task.aiReview,
  humanReview: task.humanReview,
});

/**
 * A draft task of the cycle being edited, or a new one if [task] is null: what it's to do, the
 * reviews its work goes through, and the tasks it depends on, which the graph's edges show too.
 */
export function TaskEditor({
  task,
  tasks,
  onSave,
  onDelete,
  onDependOn,
  onDropDependency,
}: {
  readonly task: Task | null;
  /** The cycle's tasks, which it may depend on. */
  readonly tasks: readonly TaskNode[];
  readonly onSave: (form: TaskForm) => void;
  readonly onDelete: () => void;
  readonly onDependOn: (id: string) => void;
  readonly onDropDependency: (id: string) => void;
}) {
  const [form, setForm] = useState(task === null ? emptyForm : formOf(task));
  const saved = task === null ? emptyForm : formOf(task);
  const changed = (Object.keys(form) as (keyof TaskForm)[]).some((key) => form[key] !== saved[key]);
  const set = <K extends keyof TaskForm>(key: K, value: TaskForm[K]) =>
    setForm((current) => ({ ...current, [key]: value }));

  const dependsOn = task?.dependsOn.map((link) => link.id) ?? [];
  const candidates = tasks.filter((node) => node.id !== task?.id && !dependsOn.includes(node.id));

  return (
    <form
      className="editor"
      onSubmit={(event) => {
        event.preventDefault();
        if (form.description.trim() !== '') {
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
          placeholder="Fix the flaky login test in https://github.com/owner/name"
        />
      </label>
      <p className="muted hint">
        Link the repositories it works on, like https://github.com/owner/name. Its work is published
        as a pull request in each, after the reviews you choose.
      </p>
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
        <button type="submit" disabled={!changed || form.description.trim() === ''}>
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
