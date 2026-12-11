import { useCallback, useEffect, useState } from 'react';
import {
  type Cycle,
  type CycleSummary,
  type Task,
  getCycle,
  getTask,
  isCurrent,
  listCycles,
} from '../api.ts';

/** How often what's shown is read again, to follow what runs, in milliseconds. */
export const pollMs = 1500;

/** Calls [read] now and every [ms] after, until [read] changes or the caller goes. */
export function usePolling(read: () => void, ms: number) {
  useEffect(() => {
    read();
    const timer = setInterval(read, ms);
    return () => clearInterval(timer);
  }, [read, ms]);
}

/** The message of [error], as the person reads it. */
export const messageOf = (error: unknown) =>
  error instanceof Error ? error.message : String(error);

/**
 * The person's cycles, the current one, and the one [viewed], read again every so often. Every
 * cycle read is kept, so going back to one shows it at once while it's read again.
 */
export function useCycles(viewed: string | null, onError: (error: unknown) => void) {
  const [cycles, setCycles] = useState<readonly CycleSummary[] | null>(null);
  const [read, setRead] = useState<ReadonlyMap<string, Cycle>>(new Map());

  const refresh = useCallback(async () => {
    try {
      // The viewed cycle alongside the list, so a cycle just opened fills in soonest
      const [summaries, viewedCycle] = await Promise.all([
        listCycles(),
        viewed === null ? null : getCycle(viewed),
      ]);
      const current = summaries.find((summary) => isCurrent(summary.state));
      const currentCycle =
        current === undefined || current.id === viewed ? null : await getCycle(current.id);
      setCycles(summaries);
      setRead((previous) => {
        const next = new Map(previous);
        for (const cycle of [viewedCycle, currentCycle]) {
          if (cycle !== null) {
            next.set(cycle.id, cycle);
          }
        }
        return next;
      });
    } catch (error) {
      onError(error);
    }
  }, [viewed, onError]);

  usePolling(
    useCallback(() => void refresh(), [refresh]),
    pollMs,
  );

  const currentId = cycles?.find((summary) => isCurrent(summary.state))?.id;
  return {
    /** The cycles, in order, or null until they're first read. */
    cycles,
    /** The current cycle, once it's read. */
    current: currentId === undefined ? null : (read.get(currentId) ?? null),
    /** The cycle [id], if it was read. */
    cycle: (id: string) => read.get(id) ?? null,
    refresh,
  };
}

/**
 * The tasks [ids] in full, read again whenever [version] changes, e.g. as their cycle is read
 * again; null until they're first read.
 */
export function useTasks(
  ids: readonly string[],
  version: unknown,
): ReadonlyMap<string, Task> | null {
  const [tasks, setTasks] = useState<ReadonlyMap<string, Task> | null>(null);
  const key = ids.join();
  const versionKey = JSON.stringify(version);
  useEffect(() => {
    let live = true;
    void Promise.all(key === '' ? [] : key.split(',').map(getTask)).then(
      (read) => {
        if (live) {
          setTasks(new Map(read.map((task) => [task.id, task])));
        }
      },
      () => {
        // Read again with the next version
      },
    );
    return () => {
      live = false;
    };
  }, [key, versionKey]);
  return tasks;
}
