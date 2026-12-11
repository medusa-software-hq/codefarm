import './Sidebar.css';
import { useState } from 'react';
import { type CycleSummary, isCurrent } from '../api.ts';
import type { Route } from '../app/route.ts';
import { cycleStateLabels } from '../model/status.ts';
import { Link } from '../ui/Link.tsx';
import { Skeleton } from '../ui/Skeleton.tsx';
import { Tip } from '../ui/Tip.tsx';

/** How many past cycles show before the rest are folded away. */
const shownHistory = 5;

/**
 * Navigation that scales with the number of cycles: the inbox first, the current cycle, the ones
 * planned after it, and the history, newest first, folded once it's long.
 */
export function Sidebar({
  cycles,
  route,
  attention,
  onNewDraft,
}: {
  /** The cycles, or null while they're first read. */
  readonly cycles: readonly CycleSummary[] | null;
  readonly route: Route;
  /** How many tasks of the current cycle need the person. */
  readonly attention: number;
  readonly onNewDraft: () => void;
}) {
  const [allHistory, setAllHistory] = useState(false);
  const current = cycles?.find((cycle) => isCurrent(cycle.state));
  const planned = cycles?.filter((cycle) => cycle.state === 'draft') ?? [];
  const past = cycles?.filter((cycle) => cycle.state === 'past').reverse() ?? [];
  const shownPast = allHistory ? past : past.slice(0, shownHistory);
  const viewed = route.page === 'cycle' ? route.id : null;

  const item = (cycle: CycleSummary, prominent = false) => (
    <Link
      key={cycle.id}
      to={{
        page: 'cycle',
        id: cycle.id,
        view: route.page === 'cycle' ? route.view : 'board',
        task: null,
      }}
      className={`nav-item${viewed === cycle.id ? ' active' : ''}${prominent ? ' prominent' : ''}`}
    >
      <span className="nav-label">
        Cycle {cycle.number}
        {prominent && (
          <span className={`chip ${cycle.state}`}>{cycleStateLabels[cycle.state]}</span>
        )}
      </span>
      <span className="nav-meta">
        {cycle.tasks === 0 ? 'empty' : `${cycle.published}/${cycle.tasks}`}
      </span>
      {prominent && cycle.tasks > 0 && (
        <span className="progress nav-progress">
          <span style={{ width: `${(100 * cycle.published) / cycle.tasks}%` }} />
        </span>
      )}
    </Link>
  );

  return (
    <nav className="sidebar">
      <div className="brand">Codefarm</div>

      <Link
        to={{ page: 'inbox', task: null }}
        className={`nav-item${route.page === 'inbox' ? ' active' : ''}`}
      >
        <span className="nav-label">Inbox</span>
        {attention > 0 && <span className="badge">{attention}</span>}
      </Link>

      <section className="nav-section">
        <h3 className="nav-heading">Now</h3>
        {cycles === null ? (
          <div className="nav-wait">
            <Skeleton width="60%" height={14} />
            <Skeleton height={4} />
          </div>
        ) : (
          current !== undefined && item(current, true)
        )}
      </section>

      <section className="nav-section">
        <h3 className="nav-heading">
          Up next
          <Tip text="Plan another cycle, to run after the current one" placement="right">
            <button className="bare nav-add" onClick={onNewDraft} aria-label="Plan another cycle">
              +
            </button>
          </Tip>
        </h3>
        {cycles === null ? (
          <div className="nav-wait">
            <Skeleton width="45%" height={14} />
          </div>
        ) : planned.length === 0 ? (
          <div className="nav-hint">Plan the next cycle while this one runs.</div>
        ) : (
          planned.map((cycle) => item(cycle))
        )}
      </section>

      {past.length > 0 && (
        <section className="nav-section">
          <h3 className="nav-heading">History</h3>
          {shownPast.map((cycle) => item(cycle))}
          {past.length > shownPast.length && (
            <button className="bare nav-more" onClick={() => setAllHistory(true)}>
              Show {past.length - shownPast.length} more
            </button>
          )}
        </section>
      )}

      <div className="spacer" />
      <section className="nav-section">
        <Link
          to={{ page: 'repositories' }}
          className={`nav-item${route.page === 'repositories' ? ' active' : ''}`}
        >
          <span className="nav-label">Repositories</span>
        </Link>
        <Link
          to={{ page: 'api-keys' }}
          className={`nav-item${route.page === 'api-keys' ? ' active' : ''}`}
        >
          <span className="nav-label">API keys</span>
        </Link>
      </section>
      <div className="nav-keys">
        <kbd>i</kbd> inbox · <kbd>.</kbd> current · <kbd>c</kbd> new task · <kbd>1</kbd>{' '}
        <kbd>2</kbd> <kbd>3</kbd> views
      </div>
    </nav>
  );
}
