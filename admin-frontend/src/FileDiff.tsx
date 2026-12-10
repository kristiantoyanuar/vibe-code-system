import { API, useApi } from "./api";
import { diff } from "./diff";
import { Message } from "./ui";

const MARKS = { same: " ", add: "+", del: "-", gap: " " };

export function FileDiff({ entry }: { entry: number }) {
  const { data, error } = useApi<{ old_value: string | null; new_value: string | null }>(`${API}/changes/entries/${entry}`, 0);
  if (!data) return <Message error={error} />;
  return <DiffLines before={data.old_value} after={data.new_value} />;
}

/** The changed lines between two texts. */
export function DiffLines({ before, after }: { before: string | null; after: string | null }) {
  return (
    <pre className="diff">
      {diff(before, after).map((line, n) => (
        <span key={n} className={line.kind}>{MARKS[line.kind]} {line.text}</span>
      ))}
    </pre>
  );
}
