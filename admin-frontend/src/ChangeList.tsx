import { useState } from "react";
import type { Change } from "./api";
import { FileDiff } from "./FileDiff";
import { when } from "./ui";

/** A link is named "FR-08 depends_on FR-07"; each code in it opens that requirement. */
function Name({ entry, href }: { entry: Change["entries"][number]; href: (code: string) => string }) {
  if (entry.entity === "item") return <a href={href(entry.code)}>{entry.code}</a>;
  if (entry.entity === "service") return <>service <a href={`#services/${entry.code}`}>{entry.code}</a></>;
  if (entry.entity === "link") {
    const [from, relation, to] = entry.code.split(" ");
    return <><a href={href(from)}>{from}</a> {relation} <a href={href(to)}>{to}</a></>;
  }
  return <>{entry.entity} {entry.code}</>;
}

/** A file's changed lines, read only when asked for. */
function Differences({ entry }: { entry: number }) {
  const [open, setOpen] = useState(false);
  return (
    <>
      {" "}
      <button className="link" onClick={() => setOpen(!open)}>{open ? "Hide changes" : "Show changes"}</button>
      {open && <FileDiff entry={entry} />}
    </>
  );
}

/** Changes, newest first as given. Small ones are open. */
export function ChangeList({ changes, href }: { changes: Change[]; href: (code: string) => string }) {
  return (
    <ul className="changes">
      {changes.map((change) => (
        <li key={change.change}>
          <details open={change.entries.length <= 6}>
            <summary>
              <b>#{change.change}</b> {when(change.created_at)} · {change.reason}{" "}
              <span className="muted">({change.entries.length})</span>
            </summary>
            <table>
              <tbody>
                {change.entries.map((entry, n) => (
                  <tr key={n}>
                    <td><Name entry={entry} href={href} /></td>
                    <td>{entry.field.replace("_", " ")}</td>
                    <td className="text">
                      {entry.old_value !== null && <del>{entry.old_value}</del>}
                      {entry.old_value !== null && " → "}
                      {entry.new_value ?? <span className="muted">none</span>}
                      {entry.entry !== null && <Differences entry={entry.entry} />}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </details>
        </li>
      ))}
    </ul>
  );
}
