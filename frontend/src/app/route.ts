import { useSyncExternalStore } from 'react';

/** How a cycle's tasks are shown. */
export type View = 'graph' | 'board' | 'list';

export const views: readonly View[] = ['graph', 'board', 'list'];

/**
 * Where the person is, as the address says: the inbox, a cycle shown one way, or a settings page,
 * with the task open beside the inbox or the cycle, if one is.
 */
export type Route =
  | { readonly page: 'inbox'; readonly task: string | null }
  | {
      readonly page: 'cycle';
      readonly id: string;
      readonly view: View;
      readonly task: string | null;
    }
  | { readonly page: 'repositories' }
  | { readonly page: 'api-keys' };

const defaultView: View = 'board';

/** The route an address names; an address it doesn't know names the inbox. */
export function parse(pathname: string, search: string): Route {
  const query = new URLSearchParams(search);
  const task = query.get('task');
  const cycle = /^\/cycles\/([^/]+)\/?$/.exec(pathname);
  if (cycle !== null) {
    const view = query.get('view');
    return {
      page: 'cycle',
      id: decodeURIComponent(cycle[1]!),
      view: views.includes(view as View) ? (view as View) : defaultView,
      task,
    };
  }
  switch (pathname) {
    case '/repositories':
      return { page: 'repositories' };
    case '/api-keys':
      return { page: 'api-keys' };
    default:
      return { page: 'inbox', task };
  }
}

/** The address of [route]. */
export function href(route: Route): string {
  const query = new URLSearchParams();
  let path: string;
  switch (route.page) {
    case 'inbox':
      path = '/';
      break;
    case 'cycle':
      path = `/cycles/${encodeURIComponent(route.id)}`;
      if (route.view !== defaultView) {
        query.set('view', route.view);
      }
      break;
    case 'repositories':
      path = '/repositories';
      break;
    case 'api-keys':
      path = '/api-keys';
      break;
  }
  if ((route.page === 'inbox' || route.page === 'cycle') && route.task !== null) {
    query.set('task', route.task);
  }
  const search = query.toString();
  return search === '' ? path : `${path}?${search}`;
}

const listeners = new Set<() => void>();

let current = parse(location.pathname, location.search);

function update() {
  const next = parse(location.pathname, location.search);
  if (href(next) !== href(current)) {
    current = next;
    for (const listener of listeners) {
      listener();
    }
  }
}

window.addEventListener('popstate', update);

/**
 * Goes to [route], as a new entry of the history, or in place of the current one with [replace],
 * e.g. for a change Back shouldn't step through.
 */
export function navigate(route: Route, { replace = false }: { replace?: boolean } = {}) {
  const address = href(route);
  if (address !== `${location.pathname}${location.search}`) {
    history[replace ? 'replaceState' : 'pushState'](null, '', address);
  }
  update();
}

/** The route the address names, following it as it changes. */
export const useRoute = (): Route =>
  useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => current,
  );

/** [route] with the task [task] open beside it, or none. */
export function withTask(route: Route, task: string | null): Route {
  switch (route.page) {
    case 'inbox':
    case 'cycle':
      return { ...route, task };
    default:
      return route;
  }
}
