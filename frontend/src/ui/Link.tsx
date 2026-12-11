import type { MouseEvent, ReactNode } from 'react';
import { type Route, href, navigate } from '../app/route.ts';

/**
 * A link to [to], followed in the page, without loading it again; a click with a modifier key opens
 * it as the browser would, e.g. in a new tab.
 */
export function Link({
  to,
  className,
  children,
}: {
  readonly to: Route;
  readonly className?: string;
  readonly children: ReactNode;
}) {
  const onClick = (event: MouseEvent<HTMLAnchorElement>) => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
      return;
    }
    event.preventDefault();
    navigate(to);
  };
  return (
    <a href={href(to)} className={className} onClick={onClick}>
      {children}
    </a>
  );
}
