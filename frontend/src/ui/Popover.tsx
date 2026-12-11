import './Popover.css';
import {
  FloatingFocusManager,
  FloatingPortal,
  autoUpdate,
  flip,
  offset,
  shift,
  useDismiss,
  useFloating,
  useInteractions,
  useRole,
} from '@floating-ui/react';
import type { ReactNode } from 'react';

/**
 * A pop-up under what opened it, to confirm a step: its [title], a line of [text], and its
 * [actions]. It closes on Escape or a click outside.
 */
export function Popover({
  open,
  onClose,
  anchor,
  title,
  text,
  actions,
}: {
  readonly open: boolean;
  readonly onClose: () => void;
  readonly anchor: ReactNode;
  readonly title: ReactNode;
  readonly text: ReactNode;
  readonly actions: ReactNode;
}) {
  const { refs, floatingStyles, context } = useFloating({
    open,
    onOpenChange: (next) => {
      if (!next) {
        onClose();
      }
    },
    placement: 'bottom-end',
    whileElementsMounted: autoUpdate,
    middleware: [offset(8), flip({ padding: 8 }), shift({ padding: 8 })],
  });
  const { getReferenceProps, getFloatingProps } = useInteractions([
    useDismiss(context),
    useRole(context, { role: 'dialog' }),
  ]);
  return (
    <>
      <span className="popover-anchor" ref={refs.setReference} {...getReferenceProps()}>
        {anchor}
      </span>
      {open && (
        <FloatingPortal>
          <FloatingFocusManager context={context}>
            <div
              ref={refs.setFloating}
              className="popover"
              style={floatingStyles}
              {...getFloatingProps()}
            >
              <span className="popover-title">{title}</span>
              <span className="popover-text">{text}</span>
              <span className="popover-actions">{actions}</span>
            </div>
          </FloatingFocusManager>
        </FloatingPortal>
      )}
    </>
  );
}
