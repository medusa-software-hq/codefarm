import './TaskDialog.css';
import { useState } from 'react';
import {
  type Cycle,
  type ListedRepository,
  type Task,
  addTask,
  deleteTask,
  editTask,
  maxTaskRepositories,
  maxTitleLength,
  setDependencies,
} from '../api.ts';
import { MarkdownEditor } from '../ui/Markdown.tsx';
import { Modal } from '../ui/Modal.tsx';
import { Tip } from '../ui/Tip.tsx';

/** What the person writes of a task. */
type Fields = {
  readonly title: string;
  readonly description: string;
  readonly repositories: readonly string[];
  readonly aiReview: boolean;
  readonly humanReview: boolean;
  readonly dependsOn: readonly string[];
};

const fieldsOf = (task: Task): Fields => ({
  title: task.title,
  description: task.description,
  repositories: task.repositories.map(({ name }) => name),
  aiReview: task.aiReview,
  humanReview: task.humanReview,
  dependsOn: task.dependsOn.map(({ id }) => id),
});

const toggled = (list: readonly string[], value: string) =>
  list.includes(value) ? list.filter((item) => item !== value) : [...list, value];

/**
 * The one dialog a task's definition is written in: adding a task to [cycle], or editing [task], a
 * draft of it, wherever it's opened from.
 */
export function TaskDialog({
  cycle,
  task,
  repositories,
  onClose,
  onSaved,
  onDeleted,
  act,
}: {
  readonly cycle: Cycle;
  /** The task edited, or none to add one. */
  readonly task?: Task;
  readonly repositories: readonly ListedRepository[];
  readonly onClose: () => void;
  readonly onSaved: (id: string) => void;
  readonly onDeleted?: () => void;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [initial] = useState<Fields>(() =>
    task === undefined
      ? {
          title: '',
          description: '',
          repositories: repositories.length === 1 ? [repositories[0]!.name] : [],
          aiReview: true,
          humanReview: true,
          dependsOn: [],
        }
      : fieldsOf(task),
  );
  const [fields, setFields] = useState(initial);
  const change = (patch: Partial<Fields>) => setFields((previous) => ({ ...previous, ...patch }));
  const others = cycle.tasks.filter(({ id }) => id !== task?.id);
  const full = fields.repositories.length >= maxTaskRepositories;
  const dirty = JSON.stringify(fields) !== JSON.stringify(initial);
  const missing =
    fields.description.trim() === ''
      ? 'Describe what to do'
      : fields.repositories.length === 0
        ? 'Pick the repositories it works on'
        : null;
  const firstLine =
    fields.description
      .split('\n')[0]
      ?.replace(/^#+\s*/, '')
      .trim() ?? '';

  const save = () =>
    void act(async () => {
      let id = task?.id;
      if (id === undefined) {
        id = await addTask(cycle.id, fields);
        if (fields.dependsOn.length > 0) {
          await setDependencies(id, fields.dependsOn);
        }
      } else {
        await editTask(id, fields);
        await setDependencies(id, fields.dependsOn);
      }
      onSaved(id);
    });

  return (
    <Modal
      title={task === undefined ? `New task in cycle ${cycle.number}` : 'Edit task'}
      onClose={onClose}
    >
      <div
        className="task-fields"
        onKeyDown={(event) => {
          if (event.key === 'Enter' && (event.metaKey || event.ctrlKey) && missing === null) {
            save();
          }
        }}
      >
        <label className="task-field">
          <span>Title</span>
          <input
            value={fields.title}
            maxLength={maxTitleLength}
            placeholder={firstLine.slice(0, maxTitleLength) || 'The first line, if left blank'}
            onChange={(event) => change({ title: event.target.value })}
          />
        </label>

        <div className="task-field">
          <span>What should the agent do?</span>
          <MarkdownEditor
            value={fields.description}
            onChange={(description) => change({ description })}
            rows={14}
            autoFocus
            placeholder={
              'Markdown. Describe the change as you would to a colleague:\n\n## Goal\n…\n\n## Done when\n- …'
            }
          />
        </div>

        <div className="task-field">
          <span>Repositories</span>
          {repositories.length === 0 ? (
            <span className="muted">List a repository under Repositories first.</span>
          ) : (
            <div className="pills">
              {repositories.map(({ name }) => {
                const on = fields.repositories.includes(name);
                return (
                  <Tip
                    key={name}
                    text={`A task works on at most ${maxTaskRepositories} repositories.`}
                    disabled={on || !full}
                  >
                    <button
                      type="button"
                      className={`pill${on ? ' on' : ''}`}
                      disabled={!on && full}
                      onClick={() => change({ repositories: toggled(fields.repositories, name) })}
                    >
                      {name}
                    </button>
                  </Tip>
                );
              })}
            </div>
          )}
        </div>

        {others.length > 0 && (
          <div className="task-field">
            <span>
              Starts after <span className="muted">· builds on their published work</span>
            </span>
            <div className="pills">
              {others.map((other) => (
                <button
                  key={other.id}
                  type="button"
                  className={`pill${fields.dependsOn.includes(other.id) ? ' on' : ''}`}
                  onClick={() => change({ dependsOn: toggled(fields.dependsOn, other.id) })}
                >
                  {other.title}
                </button>
              ))}
            </div>
          </div>
        )}

        <div className="task-field">
          <span>Before publishing</span>
          <label className="task-check">
            <input
              type="checkbox"
              checked={fields.aiReview}
              onChange={(event) => change({ aiReview: event.target.checked })}
            />
            An AI reviews the work
          </label>
          <label className="task-check">
            <input
              type="checkbox"
              checked={fields.humanReview}
              onChange={(event) => change({ humanReview: event.target.checked })}
            />
            I review it
          </label>
        </div>

        <div className="task-dialog-actions">
          {task !== undefined && onDeleted !== undefined && (
            <button
              className="danger"
              onClick={() =>
                void act(async () => {
                  await deleteTask(task.id);
                  onDeleted();
                })
              }
            >
              Delete task
            </button>
          )}
          <span className="spacer" />
          <span className="muted">⌘↵ to save</span>
          <button onClick={onClose}>Cancel</button>
          <Tip text={missing ?? ''} disabled={missing === null} placement="top-end">
            <button
              className="primary"
              disabled={missing !== null || (task !== undefined && !dirty)}
              onClick={save}
            >
              {task === undefined ? 'Add task' : 'Save changes'}
            </button>
          </Tip>
        </div>
      </div>
    </Modal>
  );
}
