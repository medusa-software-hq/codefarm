import { useState } from 'react';
import {
  type Cycle,
  type CycleState,
  type CycleSummary,
  deleteCycle,
  nextCycle,
  runCycle,
  stopCycle,
} from '../api.ts';
import { navigate } from '../app/route.ts';
import { cycleStateLabels } from '../model/status.ts';
import { Popover } from '../ui/Popover.tsx';
import { Tip } from '../ui/Tip.tsx';

const stateTips: Record<CycleState, { readonly title: string; readonly text: string }> = {
  editing: {
    title: 'Planning',
    text: 'The current cycle, not running: add, change and connect tasks, then run it.',
  },
  running: {
    title: 'Running',
    text: 'Agents work on tasks as their dependencies are published. The graph is locked until you stop it.',
  },
  done: {
    title: 'Done',
    text: 'Every task is published. Close the cycle to move on to the next.',
  },
  draft: {
    title: 'Draft',
    text: 'A plan for later: it becomes current once the cycle before it is closed.',
  },
  past: {
    title: 'History',
    text: 'Closed: kept as it was, with any task that wasn’t published left unfinished.',
  },
};

/**
 * A cycle's header: the button that runs or stops it, its number and state, its progress, and what
 * moves it on: closing it, or deleting it while it's a draft.
 */
export function CycleHeader({
  cycle,
  summary,
  act,
}: {
  readonly cycle: Pick<Cycle, 'id' | 'number' | 'state'>;
  /** What the list of cycles says of it: how many tasks it has, and how many were published. */
  readonly summary: CycleSummary | undefined;
  readonly act: (action: () => Promise<unknown>) => Promise<void>;
}) {
  const [confirmClose, setConfirmClose] = useState(false);
  const total = summary?.tasks ?? 0;
  const published = summary?.published ?? 0;
  const unfinished = total - published;

  const close = () =>
    void act(async () => {
      setConfirmClose(false);
      const next = await nextCycle();
      navigate({ page: 'cycle', id: next, view: 'board', task: null });
    });

  return (
    <header className="page-header cycle-header">
      <div className="cycle-title">
        <RunControl
          state={cycle.state}
          total={total}
          onRun={() => void act(() => runCycle(cycle.id))}
          onStop={() => void act(() => stopCycle(cycle.id))}
        />
        <h1>Cycle {cycle.number}</h1>
        <Tip title={stateTips[cycle.state].title} text={stateTips[cycle.state].text}>
          <span className={`chip cycle-state ${cycle.state}`}>{cycleStateLabels[cycle.state]}</span>
        </Tip>
        {total > 0 && (
          <span className="cycle-progress">
            <span className="progress">
              <span style={{ width: `${(100 * published) / total}%` }} />
            </span>
            {published} of {total} published
          </span>
        )}
      </div>

      <div className="cycle-actions">
        {(cycle.state === 'editing' || cycle.state === 'done') && (
          <Popover
            open={confirmClose}
            onClose={() => setConfirmClose(false)}
            anchor={
              <Tip
                placement="bottom-end"
                title="Close cycle"
                text={`Cycle ${cycle.number} becomes history, and the next one becomes current.`}
              >
                <button
                  className={cycle.state === 'done' ? 'primary' : ''}
                  onClick={() => (unfinished > 0 ? setConfirmClose(true) : close())}
                >
                  Close cycle
                </button>
              </Tip>
            }
            title={`Close cycle ${cycle.number}?`}
            text={`${unfinished} task${unfinished === 1 ? ' isn’t' : 's aren’t'} published. Closing leaves ${
              unfinished === 1 ? 'it' : 'them'
            } behind as unfinished, in history. The next cycle becomes current.`}
            actions={
              <>
                <button onClick={() => setConfirmClose(false)}>Cancel</button>
                <button className="danger-solid" onClick={close}>
                  Close anyway
                </button>
              </>
            }
          />
        )}
        {cycle.state === 'draft' && (
          <button
            className="danger"
            onClick={() =>
              void act(async () => {
                await deleteCycle(cycle.id);
                navigate({ page: 'inbox', task: null });
              })
            }
          >
            Delete draft
          </button>
        )}
      </div>
    </header>
  );
}

/** Why a cycle in each state can't run, or what running does. */
function runTip(state: CycleState, total: number): string {
  switch (state) {
    case 'editing':
      return total === 0
        ? 'Add a task first.'
        : 'Starts agents on the tasks that depend on nothing unpublished; the rest follow as their dependencies are published.';
    case 'done':
      return 'Every task is published: nothing is left to run.';
    case 'draft':
      return 'Only the current cycle runs. This one becomes current once the one before is closed.';
    case 'past':
      return 'This cycle is closed.';
    case 'running':
      return '';
  }
}

/**
 * Runs or stops the current cycle: one round button, as a media player's play and stop, of a fixed
 * size so switching doesn't move anything.
 */
function RunControl({
  state,
  total,
  onRun,
  onStop,
}: {
  readonly state: CycleState;
  readonly total: number;
  readonly onRun: () => void;
  readonly onStop: () => void;
}) {
  if (state === 'running') {
    return (
      <Tip
        title="Stop"
        text="Stops the jobs that are running; Run carries them on. Tasks can be edited meanwhile."
      >
        <button className="transport stop" onClick={onStop} aria-label="Stop">
          <svg viewBox="0 0 24 24" aria-hidden>
            <rect x="7" y="7" width="10" height="10" rx="1.5" />
          </svg>
        </button>
      </Tip>
    );
  }
  return (
    <Tip title="Run" text={runTip(state, total)}>
      <button
        className="transport run"
        onClick={onRun}
        disabled={state !== 'editing' || total === 0}
        aria-label="Run"
      >
        <svg viewBox="0 0 24 24" aria-hidden>
          <path d="M9 6.5v11a1 1 0 0 0 1.5.86l8.6-5.5a1 1 0 0 0 0-1.72l-8.6-5.5A1 1 0 0 0 9 6.5z" />
        </svg>
      </button>
    </Tip>
  );
}
