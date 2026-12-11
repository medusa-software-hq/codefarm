/** A grey, gently pulsing block standing in for content still being read. */
export function Skeleton({
  width = '100%',
  height = 12,
  className = '',
}: {
  readonly width?: number | string;
  readonly height?: number | string;
  readonly className?: string;
}) {
  return <span className={`v2-skeleton ${className}`} style={{ width, height }} aria-hidden />;
}

/** A board card's shape, while its task loads. */
export function SkeletonCard() {
  return (
    <div className="v2-card v2-card-wait" aria-hidden>
      <Skeleton width="75%" height={14} />
      <Skeleton width="45%" />
      <Skeleton width={70} height={16} />
    </div>
  );
}

/** Lines of text still being read. */
export function SkeletonLines({ lines = 3 }: { readonly lines?: number }) {
  return (
    <div className="v2-skeleton-lines" aria-busy>
      {Array.from({ length: lines }, (_, index) => (
        <Skeleton key={index} width={index === lines - 1 ? '60%' : '100%'} />
      ))}
    </div>
  );
}
