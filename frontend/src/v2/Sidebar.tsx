import { useState } from 'react';
import { type CycleSummary, isCurrent } from '../api.ts';
import type { Route } from './App.tsx';
import { cycleStateLabels } from './model.ts';
import { Skeleton } from './Skeleton.tsx';

/**
 * Navigation that scales with the number of cycles: the inbox first, the current cycle, the ones
 * planned after it, and the history, newest first, folded once it's long.
 */
export function Sidebar({
  cycles,
  loading,
  route,
  attention,
  onNavigate,
  onNewDraft,
}: {
  readonly cycles: readonly CycleSummary[];
  /** Whether the cycles are still being read for the first time. */
  readonly loading: boolean;
  readonly route: Route;
  readonly attention: number;
  readonly onNavigate: (route: Route) => void;
  readonly onNewDraft: () => void;
}) {
  const [allHistory, setAllHistory] = useState(false);
  const current = cycles.find((cycle) => isCurrent(cycle.state));
  const planned = cycles.filter((cycle) => cycle.state === 'draft');
  const past = cycles.filter((cycle) => cycle.state === 'past').reverse();
  const shownPast = allHistory ? past : past.slice(0, 5);
  const viewed = route.page === 'cycle' ? route.id : null;

  const item = (cycle: CycleSummary, prominent = false) => (
    <button
      key={cycle.id}
      className={`v2-nav-item${viewed === cycle.id ? ' active' : ''}${prominent ? ' prominent' : ''}`}
      onClick={() => onNavigate({ page: 'cycle', id: cycle.id })}
    >
      <span className="v2-nav-label">
        Cycle {cycle.number}
        {prominent && (
          <span className={`v2-chip ${cycle.state}`}>{cycleStateLabels[cycle.state]}</span>
        )}
      </span>
      <span className="v2-nav-meta">
        {cycle.tasks === 0 ? 'empty' : `${cycle.published}/${cycle.tasks}`}
      </span>
      {prominent && cycle.tasks > 0 && (
        <span className="v2-progress">
          <span style={{ width: `${(100 * cycle.published) / cycle.tasks}%` }} />
        </span>
      )}
    </button>
  );

  return (
    <nav className="v2-sidebar">
      <div className="v2-brand">Codefarm</div>

      <button
        className={`v2-nav-item${route.page === 'inbox' ? ' active' : ''}`}
        onClick={() => onNavigate({ page: 'inbox' })}
        title="Inbox (i)"
      >
        <span className="v2-nav-label">Inbox</span>
        {attention > 0 && <span className="v2-badge">{attention}</span>}
      </button>

      <div className="v2-nav-section">
        <div className="v2-nav-heading">Now</div>
        {loading ? (
          <div className="v2-nav-wait">
            <Skeleton width="60%" height={14} />
            <Skeleton height={4} />
          </div>
        ) : (
          current !== undefined && item(current, true)
        )}
      </div>

      <div className="v2-nav-section">
        <div className="v2-nav-heading">
          Up next
          <button className="v2-icon-button" title="Plan another cycle" onClick={onNewDraft}>
            +
          </button>
        </div>
        {loading ? (
          <div className="v2-nav-wait">
            <Skeleton width="45%" height={14} />
          </div>
        ) : planned.length === 0 ? (
          <div className="v2-nav-hint">Plan the next cycle while this one runs.</div>
        ) : (
          planned.map((cycle) => item(cycle))
        )}
      </div>

      {past.length > 0 && (
        <div className="v2-nav-section">
          <div className="v2-nav-heading">History</div>
          {shownPast.map((cycle) => item(cycle))}
          {past.length > shownPast.length && (
            <button className="v2-nav-more" onClick={() => setAllHistory(true)}>
              Show {past.length - shownPast.length} more
            </button>
          )}
        </div>
      )}

      <div className="v2-nav-spacer" />
      <div className="v2-nav-section">
        <button
          className={`v2-nav-item${route.page === 'repositories' ? ' active' : ''}`}
          onClick={() => onNavigate({ page: 'repositories' })}
        >
          <span className="v2-nav-label">Repositories</span>
        </button>
        <button
          className={`v2-nav-item${route.page === 'api-keys' ? ' active' : ''}`}
          onClick={() => onNavigate({ page: 'api-keys' })}
        >
          <span className="v2-nav-label">API keys</span>
        </button>
      </div>
      <div className="v2-keys">
        <kbd>i</kbd> inbox · <kbd>.</kbd> current · <kbd>c</kbd> new task · <kbd>1</kbd>
        <kbd>2</kbd>
        <kbd>3</kbd> views
      </div>
    </nav>
  );
}
