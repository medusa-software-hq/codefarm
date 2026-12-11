import './Markdown.css';
import DOMPurify from 'dompurify';
import { marked } from 'marked';
import { type ReactNode, useMemo, useState } from 'react';

/** Markdown, as people and agents write task descriptions, feedback and summaries. */
export function Markdown({
  text,
  className = '',
}: {
  readonly text: string;
  readonly className?: string;
}) {
  const html = useMemo(
    () => DOMPurify.sanitize(marked.parse(text, { async: false, gfm: true, breaks: false })),
    [text],
  );
  return <div className={`markdown ${className}`} dangerouslySetInnerHTML={{ __html: html }} />;
}

/**
 * A box to write Markdown in, as on GitHub: Write and Preview tabs over it, and [footer] under it,
 * e.g. the buttons that send what was written.
 */
export function MarkdownEditor({
  value,
  onChange,
  placeholder,
  rows = 5,
  autoFocus = false,
  footer,
}: {
  readonly value: string;
  readonly onChange: (value: string) => void;
  readonly placeholder?: string;
  readonly rows?: number;
  readonly autoFocus?: boolean;
  readonly footer?: ReactNode;
}) {
  const [preview, setPreview] = useState(false);
  return (
    <div className="editor">
      <div className="editor-tabs" role="tablist">
        <button
          type="button"
          role="tab"
          aria-selected={!preview}
          className={preview ? '' : 'active'}
          onClick={() => setPreview(false)}
        >
          Write
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={preview}
          className={preview ? 'active' : ''}
          onClick={() => setPreview(true)}
        >
          Preview
        </button>
      </div>
      <div className="editor-body">
        {preview ? (
          <div className="editor-preview" style={{ minHeight: `${rows * 1.5 + 1}em` }}>
            {value.trim() === '' ? (
              <span className="muted">Nothing to preview</span>
            ) : (
              <Markdown text={value} />
            )}
          </div>
        ) : (
          <textarea
            rows={rows}
            autoFocus={autoFocus}
            placeholder={placeholder}
            value={value}
            onChange={(event) => onChange(event.target.value)}
          />
        )}
      </div>
      {footer !== undefined && <div className="editor-footer">{footer}</div>}
    </div>
  );
}
