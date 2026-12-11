import './Tip.css';
import {
  FloatingArrow,
  FloatingPortal,
  type Placement,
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
import { type ReactNode, useRef, useState } from 'react';

/**
 * A hover tip of our own, in place of the browser's `title`: it shows after a short pause, with a
 * heading and a line or two of help. It's placed in a portal, so no scrolling or clipping container
 * cuts it off, and it flips or shifts to stay on screen.
 */
export function Tip({
  title,
  text,
  children,
  placement = 'bottom-start',
  disabled = false,
}: {
  readonly title?: ReactNode;
  readonly text: ReactNode;
  readonly children: ReactNode;
  readonly placement?: Placement;
  /** Shows no tip, e.g. when there's nothing to explain. */
  readonly disabled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const arrowRef = useRef<SVGSVGElement>(null);
  const { refs, floatingStyles, context } = useFloating({
    open: open && !disabled,
    onOpenChange: setOpen,
    placement,
    whileElementsMounted: autoUpdate,
    middleware: [
      offset(8),
      flip({ padding: 8 }),
      shift({ padding: 8 }),
      arrow({ element: arrowRef }),
    ],
  });
  const { getReferenceProps, getFloatingProps } = useInteractions([
    useHover(context, { delay: { open: 350, close: 0 }, move: false }),
    useFocus(context),
    useDismiss(context, { referencePress: true }),
    useRole(context, { role: 'tooltip' }),
  ]);
  const { isMounted, styles } = useTransitionStyles(context, { duration: 120 });
  return (
    <>
      <span className="tip-anchor" ref={refs.setReference} {...getReferenceProps()}>
        {children}
      </span>
      {isMounted && (
        <FloatingPortal>
          <div
            ref={refs.setFloating}
            className="tip"
            style={{ ...floatingStyles, ...styles }}
            {...getFloatingProps()}
          >
            <FloatingArrow ref={arrowRef} context={context} className="tip-arrow" />
            {title !== undefined && <span className="tip-title">{title}</span>}
            <span className="tip-text">{text}</span>
          </div>
        </FloatingPortal>
      )}
    </>
  );
}

/**
 * A button for an action that can't always be taken: while [blocked] says why not, it's disabled,
 * and its tip says why, so the person never presses it only to be told no.
 */
export function Action({
  blocked,
  title,
  tip,
  placement = 'top-end',
  className,
  onClick,
  children,
}: {
  /** Why it can't be taken now, or null when it can. */
  readonly blocked: string | null;
  readonly title?: ReactNode;
  /** What it does, shown while it can be taken. */
  readonly tip?: ReactNode;
  readonly placement?: Placement;
  readonly className?: string;
  readonly onClick: () => void;
  readonly children: ReactNode;
}) {
  const text = blocked ?? tip;
  const button = (
    <button className={className} disabled={blocked !== null} onClick={onClick}>
      {children}
    </button>
  );
  return text === undefined ? (
    button
  ) : (
    <Tip title={title} text={text} placement={placement}>
      {button}
    </Tip>
  );
}
