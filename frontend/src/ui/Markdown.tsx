import DOMPurify from 'dompurify';
import { marked } from 'marked';
import { useMemo } from 'react';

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
  return <div className={`v2-md ${className}`} dangerouslySetInnerHTML={{ __html: html }} />;
}
