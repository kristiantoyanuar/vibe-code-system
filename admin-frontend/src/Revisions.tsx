import { Select, SelectItem } from "@carbon/react";
import { DiffLines } from "./FileDiff";
import { Message, when } from "./ui";

// The older versions of a page, in the readers of the documents and the user guide.

export type Revision = { version: number; created_at: string; reason: string };

type Props = {
  id: string;
  /** The version the page is at, and all its versions, newest first. */
  current: number;
  versions?: Revision[];
  /** The version being compared with the current one; 0 for none. */
  value: number;
  onChange: (version: number) => void;
  /** Why the version on screen was saved. */
  shown?: Revision;
  error?: string;
};

export function RevisionHistory({ id, current, versions, value, onChange, shown, error }: Props) {
  return (
    <details>
      <summary>Revision history</summary>
      <Select id={id} labelText="Compare with current" size="sm" value={value} onChange={(e) => onChange(Number(e.target.value))}>
        <SelectItem value={0} text={`Current · v${current}`} />
        {versions?.filter((v) => v.version < current).map((v) =>
          <SelectItem key={v.version} value={v.version} text={`v${v.version} · ${when(v.created_at)} · ${v.reason}`} />)}
      </Select>
      {shown && <p>v{shown.version} · {shown.reason}</p>}
      {error && <Message error={error} />}
    </details>
  );
}

type Compared = { from: number; to: number; before: string; after: string; title: string };

/** What changed since an older version, above that version's own text. */
export function Comparison({ from, to, before, after, title }: Compared) {
  return (
    <>
      <h3>Changes from v{from} to v{to}</h3>
      <DiffLines before={before} after={after} />
      <h3>{title} · v{from}</h3>
    </>
  );
}
