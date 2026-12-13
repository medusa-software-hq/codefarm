import './Status.css';
import { type Status, type Tone, shortName } from '../model/status.ts';

/** A dot in a status's tone: pulsing while running, dashed for a draft. */
export const Dot = ({ tone }: { readonly tone: Tone }) => <span className={`dot ${tone}`} />;

/** A task's status, as its dot and label. */
export const StatusLabel = ({ status }: { readonly status: Status }) => (
  <span className={`status ${status.tone}`}>
    <Dot tone={status.tone} />
    {status.label}
  </span>
);

/** The repositories a task works on, by their short names, or in full with [full]. */
export const RepositoryTags = ({
  names,
  full = false,
}: {
  readonly names: readonly string[];
  readonly full?: boolean;
}) => (
  <span className="repositories">
    {names.map((name) => (
      <span key={name} className="repository" title={full ? undefined : name}>
        {full ? name : shortName(name)}
      </span>
    ))}
  </span>
);
