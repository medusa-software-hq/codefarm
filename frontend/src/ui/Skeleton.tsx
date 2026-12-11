import './Skeleton.css';

/**
 * A grey, gently shimmering block standing in for content still being read. It waits a moment
 * before showing, so a quick load never flashes it.
 */
export function Skeleton({
  width = '100%',
  height = 12,
}: {
  readonly width?: number | string;
  readonly height?: number | string;
}) {
  return <span className="skeleton" style={{ width, height }} aria-hidden />;
}

/** Lines of text still being read. */
export function SkeletonLines({ lines = 3 }: { readonly lines?: number }) {
  return (
    <span className="skeleton-lines" aria-hidden>
      {Array.from({ length: lines }, (_, index) => (
        <Skeleton key={index} width={index === lines - 1 ? '60%' : '100%'} />
      ))}
    </span>
  );
}
