import { type Schema, useApi } from "./api";
import { Erd } from "./Erd";
import { Migrations } from "./Migrations";
import { Tables } from "./Tables";
import { Message } from "./ui";

const VIEWS = { diagram: "Diagram", tables: "Tables", migrations: "Migrations" };

/** The data model is the application's real tables: drawn, or listed one by one. */
export function DataModel({ selected, params, refresh }: { selected?: string; params: URLSearchParams; refresh: number }) {
  const { data, error } = useApi<Schema>("/api/db/schema", refresh);
  const view = selected === "tables" || selected === "migrations" ? selected : "diagram";

  return (
    <>
      <nav className="views">
        {Object.entries(VIEWS).map(([key, label]) => (
          <a key={key} href={`#datamodel/${key}`} className={key === view ? "selected" : ""}>{label}</a>
        ))}
      </nav>
      {view === "migrations" ? (
        <Migrations refresh={refresh} />
      ) : !data ? (
        <Message error={error} />
      ) : !data.tables.length && !data.others.length ? (
        <Message empty="No tables yet. They appear here once a migration has been applied." />
      ) : view === "tables" ? (
        <Tables schema={data} params={params} refresh={refresh} />
      ) : (
        <Erd schema={data} columns={params.get("columns") === "true"} />
      )}
    </>
  );
}
