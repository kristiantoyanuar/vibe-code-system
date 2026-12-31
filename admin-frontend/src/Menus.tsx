import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import { API, useApi } from "./api";
import { Message } from "./ui";

type Entry = { code: string; title: string; section: string | null; screen: string | null; requirements: string[]; path: { code: string; name: string }[]; roles: string[] };

/** The main app's menu as it is: what each entry opens, who sees it and why. Changed with the menu_ tools. */
export function Menus({ refresh }: { refresh: number }) {
  const { data, error } = useApi<Entry[]>(`${API}/menus`, refresh);
  if (!data) return <Message error={error} />;
  if (!data.length) return <Message empty="No menu entries yet. They are saved with menu_save." />;
  return (
    <div className="pane">
      <p className="muted">In the order the main app shows them. Who sees an entry comes from the agreed "can" links of its requirements.</p>
      <Table size="sm">
        <TableHead><TableRow>{["Entry", "Group and section", "Screen", "Requirements", "Seen by"].map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
        <TableBody>
          {data.map((e) => (
            <TableRow key={e.code}>
              <TableCell>{e.title} <span className="muted">{e.code}</span></TableCell>
              <TableCell>{[...e.path.map((m) => m.name), ...(e.section ? [e.section] : [])].join(" / ") || <span className="muted">none</span>}</TableCell>
              <TableCell>{e.screen ? <a href={`#screens/${e.screen}`}>{e.screen}</a> : <span className="muted">placeholder</span>}</TableCell>
              <TableCell>
                {e.requirements.map((c, i) => <span key={c}>{i > 0 && ", "}<a href={`#requirements/${c}`}>{c}</a></span>)}
              </TableCell>
              <TableCell>{e.roles.length ? e.roles.join(", ") : <span className="muted">nobody</span>}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  );
}
