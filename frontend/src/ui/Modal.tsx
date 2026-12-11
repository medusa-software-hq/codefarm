import './Modal.css';
import { FloatingFocusManager, FloatingPortal, useFloating } from '@floating-ui/react';
import type { ReactNode } from 'react';

/** A dialog over the page, titled [title]: closes on Escape, or a click beside it. */
export function Modal({
  title,
  onClose,
  children,
}: {
  readonly title: ReactNode;
  readonly onClose: () => void;
  readonly children: ReactNode;
}) {
  const { refs, context } = useFloating({ open: true, onOpenChange: onClose });
  return (
    <FloatingPortal>
      <div className="modal-backdrop" onMouseDown={onClose}>
        <FloatingFocusManager context={context}>
          <div
            ref={refs.setFloating}
            className="modal"
            role="dialog"
            aria-modal
            onMouseDown={(event) => event.stopPropagation()}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                event.stopPropagation();
                onClose();
              }
            }}
          >
            <header className="modal-header">
              <h2>{title}</h2>
              <button className="bare close" onClick={onClose} aria-label="Close">
                ×
              </button>
            </header>
            {children}
          </div>
        </FloatingFocusManager>
      </div>
    </FloatingPortal>
  );
}
