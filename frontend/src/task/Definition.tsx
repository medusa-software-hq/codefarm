import { useState } from 'react';
import type { Cycle, Task, TaskLink } from '../api.ts';
import { frozenReason, statusOf } from '../model/status.ts';
import { Markdown } from '../ui/Markdown.tsx';
import { Dot, RepositoryTags } from '../ui/Status.tsx';

/** How long a description is, in characters, before it's shown folded. */
const foldedLength = 900;

const reviewsText = (task: Task) =>
  task.aiReview && task.humanReview
    ? 'An AI, then you'
    : task.aiReview
      ? 'An AI only'
      : task.humanReview
        ? 'You only'
        : 'None: published as soon as it’s submitted';

/**
 * A task's definition, read-only, in full: what to do, where, after what, and how it's reviewed;
 * with the button that edits it while it's a draft, or why it can't change now.
 */
export function Definition({
  task,
  cycle,
  onEdit,
  onOpen,
}: {
  readonly task: Task;
  readonly cycle: Cycle;
  readonly onEdit: () => void;
  readonly onOpen: (id: string) => void;
}) {
  const [expanded, setExpanded] = useState(false);
  const frozen = frozenReason(task.stage, cycle);
  const folded = task.description.length > foldedLength && !expanded;

  const links = (tasks: readonly TaskLink[]) => (
    <span className="definition-links">
      {tasks.map((link) => (
        <button key={link.id} className="definition-link" onClick={() => onOpen(link.id)}>
          <Dot tone={statusOf(link.stage, null, cycle.state).tone} />
          {link.title}
        </button>
      ))}
    </span>
  );

  return (
    <div className="panel-body">
      <div className={`definition-bar ${frozen === null ? 'draft' : 'frozen'}`}>
        {frozen === null ? (
          <>
            <span>✎ A draft: it can change until the cycle runs.</span>
            <button className="primary" onClick={onEdit}>
              Edit
            </button>
          </>
        ) : (
          <span>🔒 {frozen}</span>
        )}
      </div>

      <dl className="definition-properties">
        <dt>Repositories</dt>
        <dd>
          <RepositoryTags names={task.repositories.map(({ name }) => name)} full />
        </dd>
        <dt>Starts after</dt>
        <dd>
          {task.dependsOn.length === 0 ? (
            <span className="muted">Nothing: starts when the cycle runs</span>
          ) : (
            links(task.dependsOn)
          )}
        </dd>
        {task.dependents.length > 0 && (
          <>
            <dt>Unblocks</dt>
            <dd>{links(task.dependents)}</dd>
          </>
        )}
        <dt>Reviewed by</dt>
        <dd>{reviewsText(task)}</dd>
        <dt>Branch</dt>
        <dd>
          <code>{task.branch}</code>
        </dd>
      </dl>

      <div className={`definition-description${folded ? ' folded' : ''}`}>
        <Markdown text={task.description} />
        {folded && (
          <button className="definition-more" onClick={() => setExpanded(true)}>
            Show all
          </button>
        )}
      </div>
    </div>
  );
}
