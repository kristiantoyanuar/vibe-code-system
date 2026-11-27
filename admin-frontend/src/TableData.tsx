import { type Rows, useApi } from "./api";
import { link } from "./Tables";
import { Message } from "./ui";

/** A table's rows, read-only. Search, sorting and the page are kept in the address. */
export function TableData({ table, params, refresh }: { table: string; params: URLSearchParams; refresh: number }) {
  const search = params.get("search") ?? "";
  const sort = params.get("sort") ?? "";
  const desc = params.get("desc") === "true";
  const offset = Number(params.get("offset")) || 0;

  const query = new URLSearchParams({ offset: String(offset), desc: String(desc) });
  if (search) query.set("search", search);
  if (sort) query.set("sort", sort);
  const { data, error } = useApi<Rows>(`/api/db/tables/${encodeURIComponent(table)}/rows?${query}`, refresh);

  /** The address of this view with some settings changed. Empty ones are left out. */
  const view = (changes: Record<string, string>) => {
    const all = { search, sort, desc: desc ? "true" : "", offset: offset ? String(offset) : "", ...changes };
    return link(table, Object.fromEntries(Object.entries(all).filter(([, value]) => value)));
  };

  return (
    <>
      <form
        className="filters"
        key={search}
        onSubmit={(event) => {
          event.preventDefault();
          const text = new FormData(event.currentTarget).get("search") as string;
          location.hash = view({ search: text, offset: "" });
        }}
      >
        <input type="search" name="search" defaultValue={search} placeholder="Search all columns" />
        <button type="submit">Search</button>
        {search && <a href={view({ search: "", offset: "" })}>Clear</a>}
        {data && (
          <span className="muted">
            {data.rows.length ? `${data.offset + 1} to ${data.offset + data.rows.length} of ${data.total}` : `0 of ${data.total}`}
          </span>
        )}
        {offset > 0 && <a href={view({ offset: String(Math.max(0, offset - (data?.limit ?? 100)) || "") })}>Previous</a>}
        {data && data.offset + data.rows.length < data.total && (
          <a href={view({ offset: String(data.offset + data.limit) })}>Next</a>
        )}
      </form>
      {!data ? (
        <Message error={error} />
      ) : (
        <table className="matrix rows">
          <thead>
            <tr>
              {data.columns.map((column) => (
                <th key={column}>
                  <a href={view({ sort: column, desc: sort === column && !desc ? "true" : "", offset: "" })}>
                    {column}{sort === column && (desc ? " ↓" : " ↑")}
                  </a>
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {data.rows.map((row, i) => (
              <tr key={i}>
                {row.map((value, j) => (
                  <td key={j} title={value ?? undefined}>{value ?? <span className="muted">null</span>}</td>
                ))}
              </tr>
            ))}
            {!data.rows.length && (
              <tr><td colSpan={data.columns.length} className="muted">{search ? "Nothing matches." : "No rows."}</td></tr>
            )}
          </tbody>
        </table>
      )}
    </>
  );
}
