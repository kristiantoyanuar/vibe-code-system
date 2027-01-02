import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import type { ReactNode } from "react";

// The little Markdown a service's README needs: headings, paragraphs, lists, tables and code. Everything becomes
// React text, never HTML, because the text is written by whoever writes the service.

function renderInline(text: string, documents?: ReadonlySet<string>): ReactNode[] {
  return text.split(/(\[[^\]]+\]\((?:doc:[a-z][a-z0-9-]{1,59}|https?:\/\/[^\s)]+)\)|`[^`]+`|\*\*[^*]+\*\*)/).map((part, i) => {
    if (part.length > 2 && part.startsWith("`") && part.endsWith("`")) return <code key={i}>{part.slice(1, -1)}</code>;
    if (part.length > 4 && part.startsWith("**") && part.endsWith("**")) return <strong key={i}>{part.slice(2, -2)}</strong>;
    const link = documents && part.match(/^\[([^\]]+)\]\(doc:([a-z][a-z0-9-]{1,59})\)$/);
    if (link && documents) return documents.has(link[2])
      ? <a key={i} href={`#documents/${link[2]}`}>{link[1]}</a>
      : <span key={i}>{link[1]} (unavailable)</span>;
    const external = documents && part.match(/^\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)$/);
    if (external) return <a key={i} href={external[2]} target="_blank" rel="noopener noreferrer">{external[1]}</a>;
    return part;
  });
}

const cells = (line: string) => line.trim().replace(/^\||\|$/g, "").split("|").map((cell) => cell.trim());
const ITEM = /^\s*(?:[-*]|\d+\.)\s+/;
const starts = (line: string) => /^(#{1,6}\s|```|\|)/.test(line) || ITEM.test(line);

export function Markdown({ text, documents, title }: { text: string; documents?: ReadonlySet<string>; title?: string }) {
  const inline = (value: string) => renderInline(value, documents);
  const lines = text.split(/\r?\n/);
  // A document can include its own title. Keep the stored source intact for revision comparisons.
  const first = lines.findIndex(line => line.trim() !== "");
  const repeated = title && lines[first]?.match(/^#\s+(.+)$/)?.[1].trim() === title.trim();
  const sectionDepth = repeated || !lines.some(line => /^#\s/.test(line)) ? 2 : 1;
  const blocks: ReactNode[] = [];
  let i = repeated ? first + 1 : 0;
  const take = (more: (line: string) => boolean) => {
    const taken: string[] = [];
    while (i < lines.length && more(lines[i])) taken.push(lines[i++]);
    return taken;
  };

  while (i < lines.length) {
    const line = lines[i];
    const key = i;
    const heading = /^(#{1,6})\s+(.*)/.exec(line);
    if (!line.trim()) {
      i++;
    } else if (heading) {
      i++;
      const depth = heading[1].length;
      const Level = documents
        ? (["h3", "h4", "h5", "h6"] as const)[Math.min(3, Math.max(0, depth - sectionDepth))]
        : depth === 1 ? "h3" : "h4";
      blocks.push(<Level key={key}>{inline(heading[2])}</Level>);
    } else if (line.startsWith("```")) {
      i++;
      const code = take((l) => !l.startsWith("```"));
      i++;
      blocks.push(<pre key={key}><code>{code.join("\n")}</code></pre>);
    } else if (line.startsWith("|")) {
      const rows = take((l) => l.startsWith("|")).filter((l) => !/^\|[\s:|-]+$/.test(l)).map(cells);
      blocks.push(
        <Table size="sm" key={key}>
          <TableHead><TableRow>{rows[0]?.map((cell, c) => <TableHeader key={c}>{inline(cell)}</TableHeader>)}</TableRow></TableHead>
          <TableBody>
            {rows.slice(1).map((row, r) => (
              <TableRow key={r}>{row.map((cell, c) => <TableCell key={c}>{inline(cell)}</TableCell>)}</TableRow>
            ))}
          </TableBody>
        </Table>,
      );
    } else if (ITEM.test(line)) {
      const List = /^\s*\d/.test(line) ? "ol" : "ul";
      const items: string[] = [];
      for (const l of take((l) => ITEM.test(l) || /^\s+\S/.test(l))) {
        if (ITEM.test(l)) items.push(l.replace(ITEM, ""));
        else items[items.length - 1] += " " + l.trim();
      }
      blocks.push(<List key={key}>{items.map((item, n) => <li key={n}>{inline(item)}</li>)}</List>);
    } else {
      i++;
      const paragraph = [line, ...take((l) => !!l.trim() && !starts(l))];
      blocks.push(<p key={key}>{inline(paragraph.join(" "))}</p>);
    }
  }
  return <div className="readme">{blocks}</div>;
}
