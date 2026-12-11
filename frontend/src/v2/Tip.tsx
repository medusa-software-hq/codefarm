import {
  FloatingArrow,
  FloatingPortal,
  arrow,
  autoUpdate,
  flip,
  offset,
  shift,
  useDismiss,
  useFloating,
  useFocus,
  useHover,
  useInteractions,
  useRole,
  useTransitionStyles,
} from '@floating-ui/react';
import { type ReactNode, useEffect, useRef, useState } from 'react';

/**
 * A hover tip of our own, in place of the browser's `title`: shows after a short pause, with a
 * heading and a line or two of help. Floating UI places it in a portal, so no scrolling or
 * clipping container cuts it off, and flips or shifts it to stay on screen.
 */
export function Tip({
  title,
  text,
  children,
  up = false,
  align = 'start',
  disabled = false,
}: {
  readonly title?: ReactNode;
  readonly text: ReactNode;
  readonly children: ReactNode;
  readonly up?: boolean;
  readonly align?: 'start' | 'center' | 'end';
  /** Shows no tip, e.g. when there's nothing to explain. */
  readonly disabled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const arrowRef = useRef<SVGSVGElement>(null);
  const side = up ? 'top' : 'bottom';
  const { refs, floatingStyles, context } = useFloating({
    open: open && !disabled,
    onOpenChange: setOpen,
    placement: align === 'center' ? side : `${side}-${align}`,
    whileElementsMounted: autoUpdate,
    middleware: [
      offset(8),
      flip({ padding: 8 }),
      shift({ padding: 8 }),
      arrow({ element: arrowRef }),
    ],
  });
  const hover = useHover(context, { delay: { open: 350, close: 0 }, move: false });
  const focus = useFocus(context);
  const dismiss = useDismiss(context, { referencePress: true });
  const role = useRole(context, { role: 'tooltip' });
  const { getReferenceProps, getFloatingProps } = useInteractions([hover, focus, dismiss, role]);
  const { isMounted, styles } = useTransitionStyles(context, { duration: 120 });
  return (
    <>
      <span className="v2-tip" ref={refs.setReference} {...getReferenceProps()}>
        {children}
      </span>
      {isMounted && (
        <FloatingPortal>
          <div
            ref={refs.setFloating}
            className="v2-tip-bubble"
            style={{ ...floatingStyles, ...styles }}
            {...getFloatingProps()}
          >
            <FloatingArrow ref={arrowRef} context={context} fill="#1d1d1b" width={12} height={6} />
            {title !== undefined && <span className="v2-tip-title">{title}</span>}
            <span className="v2-tip-text">{text}</span>
          </div>
        </FloatingPortal>
      )}
    </>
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
