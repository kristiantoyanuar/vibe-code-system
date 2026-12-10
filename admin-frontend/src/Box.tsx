import { Button, InlineLoading, InlineNotification, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@carbon/react";
import { Download } from "@carbon/icons-react";
import { useState } from "react";
import { API, SESSION_LOST, useApi, type BoxSummary } from "./api";
import { Import } from "./Import";
import { Message, Warning, when } from "./ui";

const COUNTS: [Exclude<keyof BoxSummary["counts"], "appTables">, string][] = [
  ["requirements", "Requirements"],
  ["links", "Links"],
  ["modules", "Modules"],
  ["users", "Users"],
  ["activeAdmins", "Active users with the role ADMIN"],
  ["processVersions", "Process versions"],
  ["serviceVersions", "Service versions"],
  ["migrations", "Applied migrations"],
];

/** What the box holds, the export of all of it, and the import of another box's export. */
export function Box({ refresh }: { refresh: number }) {
  const [reload, setReload] = useState(0);
  const summary = useApi<BoxSummary>(`${API}/export/summary`, refresh + reload);
  const [state, setState] = useState<{ busy: boolean; error?: string; done?: string }>({ busy: false });

  async function download() {
    setState({ busy: true });
    try {
      const response = await fetch(`${API}/export`).catch(() => {
        throw new Error("The server cannot be reached");
      });
      if (response.status === 401 || response.status === 403) dispatchEvent(new Event(SESSION_LOST));
      if (!response.ok) {
        const answer = await response.json().catch(() => undefined);
        const reason = response.status === 409 ? "An export is already running. Try again when it is done." : answer?.message;
        throw new Error(reason || `The server answered ${response.status}`);
      }
      // The browser keeps a large blob on disk, not in the page's memory.
      const blob = await response.blob();
      const name = /filename="([^"]+)"/.exec(response.headers.get("Content-Disposition") ?? "")?.[1] ?? "superengineer-box.zip";
      const link = document.createElement("a");
      link.href = URL.createObjectURL(blob);
      link.download = name;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
      setState({ busy: false, done: name });
    } catch (error) {
      setState({ busy: false, error: (error as Error).message });
    }
  }

  const data = summary.data;
  return (
    <div className="pane">
      <Warning
        title="Keep the export private."
        text="The file holds every user's password hash and all service code. Whoever has it has both. Sessions are not in it."
      />
      <p className="filters">
        <Button
          renderIcon={Download}
          onClick={download}
          disabled={state.busy}
        >
          Download export
        </Button>
        {state.busy && <InlineLoading description="Making the export. A large database takes a while." />}
        {state.done && <span className="muted">Downloaded {state.done}</span>}
      </p>
      {state.error && <InlineNotification kind="error" lowContrast hideCloseButton title="Export failed:" subtitle={state.error} />}

      <h2>What an export holds now</h2>
      <p className="filters">
        <Button kind="tertiary" size="sm" onClick={() => setReload((n) => n + 1)}>
          Refresh
        </Button>
        {data && <span className="muted">Counted {when(data.createdAt)}. PostgreSQL {data.postgresMajor}, platform migration {data.platformMigration ?? "none"}.</span>}
      </p>
      {!data && <Message error={summary.error} />}
      {data && (
        <>
          <Table size="sm">
            <TableHead>
              <TableRow>
                <TableHeader>What</TableHeader>
                <TableHeader>Count</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {COUNTS.map(([key, title]) => (
                <TableRow key={key}>
                  <TableCell>{title}</TableCell>
                  <TableCell>{data.counts[key]}</TableCell>
                </TableRow>
              ))}
              {Object.entries(data.counts.appTables).map(([table, rows]) => (
                <TableRow key={table}>
                  <TableCell>Rows in app.{table}</TableCell>
                  <TableCell>{rows}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <h2>Deployed services</h2>
          {data.services.length === 0 && <p className="muted">None.</p>}
          {data.services.map((s) => (
            <p key={s.name}>{s.name}, version {s.version}</p>
          ))}
          <h2>Saved processes</h2>
          {data.processes.length === 0 && <p className="muted">None.</p>}
          {data.processes.map((p) => (
            <p key={p.name}>{p.name}, newest version {p.version}</p>
          ))}
        </>
      )}
      <Import refresh={refresh + reload} />
    </div>
  );
}
