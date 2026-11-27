import { type Schema, useApi } from "./api";
import { Erd } from "./Erd";
import { Message } from "./ui";

/** The data model is the application's real tables, drawn. */
export function DataModel({ refresh }: { refresh: number }) {
  const { data, error } = useApi<Schema>("/api/db/schema", refresh);
  if (!data) return <Message error={error} />;
  if (!data.tables.length) {
    return <Message empty="No tables yet. The diagram appears here once a migration has been applied." />;
  }
  return <Erd schema={data} />;
}
