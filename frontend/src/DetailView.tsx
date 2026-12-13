import { Button, InlineNotification, Modal, SkeletonText } from "@carbon/react";
import { useCallback, useEffect, useState } from "react";
import { show } from "./format";
import { screenHash } from "./pages";
import { call, valueAt, type Button as Action, type DetailPage, type Params } from "./screenData";

/** One record, read only, with buttons that call an API or open another screen. */
export function DetailView({ page, params }: { page: DetailPage; params: Params }) {
  const [record, setRecord] = useState<unknown>();
  const [problem, setProblem] = useState("");
  const [asking, setAsking] = useState<Action>();
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    setProblem("");
    return call(page.source.api, params).then(setRecord, (error: Error) => setProblem(error.message));
  }, [page, params]);

  useEffect(() => {
    setRecord(undefined);
    load();
  }, [load]);

  async function run(action: Action) {
    setAsking(undefined);
    if (action.api) {
      setBusy(true);
      try {
        await call(action.api, params);
      } catch (error) {
        setProblem((error as Error).message);
        setBusy(false);
        return;
      }
      setBusy(false);
    }
    if (action.open) location.hash = screenHash(action.open, params);
    else await load();
  }

  return (
    <>
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      {!record && !problem && <SkeletonText paragraph lineCount={4} />}
      {record !== undefined && (
        <dl className="screen-detail">
          {page.fields.map((field) => (
            <div key={field.field}>
              <dt>{field.title}</dt>
              <dd>{show(valueAt(record, field.field), field.format)}</dd>
            </div>
          ))}
        </dl>
      )}
      {record !== undefined && page.actions && (
        <div className="screen-actions">
          {page.actions.map((action) => (
            <Button
              key={action.label}
              kind={action.style === "danger" ? "danger" : action.style === "secondary" ? "secondary" : "primary"}
              disabled={busy}
              onClick={() => (action.confirm ? setAsking(action) : run(action))}
            >
              {action.label}
            </Button>
          ))}
        </div>
      )}
      <Modal
        open={asking !== undefined}
        danger={asking?.style === "danger"}
        modalHeading={asking?.confirm ?? ""}
        primaryButtonText={asking?.label ?? ""}
        secondaryButtonText="Cancel"
        size="xs"
        onRequestClose={() => setAsking(undefined)}
        onRequestSubmit={() => asking && run(asking)}
      />
    </>
  );
}
