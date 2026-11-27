import { useApi } from "./api";
import { diff } from "./diff";
import { Message } from "./ui";

const MARKS = { same: " ", add: "+", del: "-", gap: " " };

export function FileDiff({ entry }: { entry: number }) {
  const { data, error } = useApi<{ old_value: string | null; new_value: string | null }>(`/api/changes/entries/${entry}`, 0);
  if (!data) return <Message error={error} />;
  return (
    <pre className="diff">
      {diff(data.old_value, data.new_value).map((line, n) => (
        <span key={n} className={line.kind}>{MARKS[line.kind]} {line.text}</span>
      ))}
    </pre>
  );
}
