import { type Schema, useApi } from "./api";
import { Documents } from "./Documents";
import { Erd } from "./Erd";
import { Message } from "./ui";

/** The real tables as a diagram, then the saved document, folded away once there is something to draw. */
export function DataModel({ selected, refresh }: { selected?: string; refresh: number }) {
  const { data, error } = useApi<Schema>("/api/db/schema", refresh);
  if (!data && !error) return <Message />;

  return (
    <>
      {!data ? (
        <Message error={error} />
      ) : data.tables.length ? (
        <Erd schema={data} />
      ) : (
        <p className="muted">No tables yet. The diagram appears here once a migration has been applied.</p>
      )}
      <details className="document" open={!data?.tables.length}>
        <summary>Data model document (the design as written)</summary>
        <Documents type="data_model" selected={selected} refresh={refresh} />
      </details>
    </>
  );
}
