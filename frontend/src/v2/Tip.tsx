import { type ReactNode, useEffect, useRef, useState } from 'react';

/**
 * A hover tip of our own, in place of the browser's `title`: shows after a short pause, with a
 * heading and a line or two of help, below what it explains (or above, with `up`).
 */
export function Tip({
  title,
  text,
  children,
  up = false,
  align = 'start',
}: {
  readonly title?: ReactNode;
  readonly text: ReactNode;
  readonly children: ReactNode;
  readonly up?: boolean;
  readonly align?: 'start' | 'center' | 'end';
}) {
  return (
    <span className="v2-tip">
      {children}
      <span className={`v2-tip-bubble ${up ? 'up' : 'down'} ${align}`} role="tooltip">
        {title !== undefined && <span className="v2-tip-title">{title}</span>}
        <span className="v2-tip-text">{text}</span>
      </span>
    </span>
  );
}

/**
 * A pop-up anchored under what opened it, to confirm a step: closes on Escape or a click outside.
 */
export function Popover({
  open,
  onClose,
  anchor,
  children,
}: {
  readonly open: boolean;
  readonly onClose: () => void;
  readonly anchor: ReactNode;
  readonly children: ReactNode;
}) {
  const ref = useRef<HTMLSpanElement>(null);
  const [shown, setShown] = useState(false);
  useEffect(() => {
    setShown(open);
    if (!open) {
      return;
    }
    const onDown = (event: MouseEvent) => {
      if (ref.current !== null && !ref.current.contains(event.target as Node)) {
        onClose();
      }
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        onClose();
      }
    };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener('keydown', onKey);
    };
  }, [open, onClose]);
  return (
    <span className="v2-popover-anchor" ref={ref}>
      {anchor}
      {shown && (
        <span className="v2-popover" role="dialog">
          {children}
        </span>
      )}
    </span>
  );
}
