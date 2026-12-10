import { ContentSwitcher, Switch } from "@carbon/react";
import { API, type Schema, useApi } from "./api";
import { Erd } from "./Erd";
import { Migrations } from "./Migrations";
import { Tables } from "./Tables";
import { Message } from "./ui";

const VIEWS = { diagram: "Diagram", tables: "Tables", migrations: "Migrations" };

/** The data model is the application's real tables: drawn, or listed one by one. */
export function DataModel({ selected, params, refresh }: { selected?: string; params: URLSearchParams; refresh: number }) {
  const { data, error } = useApi<Schema>(`${API}/db/schema`, refresh);
  const view = selected === "tables" || selected === "migrations" ? selected : "diagram";

  return (
    <>
      <div className="views">
        <ContentSwitcher size="sm" aria-label="View" selectedIndex={Object.keys(VIEWS).indexOf(view)}
          onChange={({ name }) => (location.hash = `#datamodel/${name}`)}>
          {Object.entries(VIEWS).map(([key, label]) => <Switch key={key} name={key} text={label} />)}
        </ContentSwitcher>
      </div>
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
