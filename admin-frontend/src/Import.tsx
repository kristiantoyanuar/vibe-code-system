import {
  Button,
  FileUploaderButton,
  InlineLoading,
  InlineNotification,
  ProgressBar,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  TextInput,
} from "@carbon/react";
import { useCallback, useEffect, useState } from "react";
import { API, SESSION_LOST, SIGN_IN_NOTICE, errorText, type BoxSummary, type ImportStatus } from "./api";
import { Warning, when } from "./ui";

/** Typed to replace or go back. The server checks the same text, sent in the header X-Confirm. */
const PHRASE = "replace this box";

const ROWS: [string, (m: BoxSummary) => string | number][] = [
  ["Created", (m) => when(m.createdAt)],
  ["PostgreSQL major version", (m) => m.postgresMajor],
  ["Platform migration", (m) => m.platformMigration ?? "none"],
  ["Requirements", (m) => m.counts.requirements],
  ["Links", (m) => m.counts.links],
  ["Modules", (m) => m.counts.modules],
  ["Users", (m) => m.counts.users],
  ["Active users with the role ADMIN", (m) => m.counts.activeAdmins],
  ["Process versions", (m) => m.counts.processVersions],
  ["Service versions", (m) => m.counts.serviceVersions],
  ["Applied migrations", (m) => m.counts.migrations],
  ["Tables in app", (m) => Object.keys(m.counts.appTables).length],
  ["Rows in those tables", (m) => Object.values(m.counts.appTables).reduce((sum, n) => sum + n, 0)],
  ["Deployed services", (m) => (m.services.length ? m.services.map((s) => `${s.name} v${s.version}`).join(", ") : "none")],
  ["Saved processes", (m) => (m.processes.length ? m.processes.map((p) => `${p.name} v${p.version}`).join(", ") : "none")],
];

type Answer = { status: number; text: string };

/** XMLHttpRequest, not fetch: only it reports how much of an upload has been sent. */
function request(method: string, path: string, body?: XMLHttpRequestBodyInit, headers: Record<string, string> = {}, progress?: (done: number) => void) {
  return new Promise<Answer>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open(method, path);
    Object.entries(headers).forEach(([name, value]) => xhr.setRequestHeader(name, value));
    if (progress) xhr.upload.onprogress = (event) => event.lengthComputable && progress(event.loaded / event.total);
    xhr.onload = () => resolve({ status: xhr.status, text: xhr.responseText });
    xhr.onerror = () => reject(new Error("The server cannot be reached"));
    xhr.send(body);
  });
}

const megabytes = (bytes: number) => `${(bytes / 1024 / 1024).toFixed(1)} MB`;

/**
 * Import: choose a file, see what it would replace, then replace. Nothing live changes until the second step,
 * and that one needs the phrase typed. Afterwards everybody, also this user, is signed out.
 */
export function Import({ refresh }: { refresh: number }) {
  const [status, setStatus] = useState<ImportStatus>();
  const [file, setFile] = useState<File>();
  const [progress, setProgress] = useState<number>();
  const [working, setWorking] = useState("");
  const [error, setError] = useState("");
  const [phrase, setPhrase] = useState("");
  const [backPhrase, setBackPhrase] = useState("");

  const leave = useCallback((text: string) => {
    // The sign-in page says why the user is there.
    dispatchEvent(new CustomEvent(SIGN_IN_NOTICE, { detail: text }));
    dispatchEvent(new Event(SESSION_LOST));
  }, []);

  const load = useCallback(async () => {
    try {
      const answer = await request("GET", `${API}/import/status`);
      if (answer.status === 401 || answer.status === 403) {
        dispatchEvent(new Event(SESSION_LOST));
        return;
      }
      if (answer.status !== 200) throw new Error(errorText(answer.status, answer.text));
      const data = JSON.parse(answer.text) as ImportStatus;
      if (data.state === "done" && !("maxBytes" in data)) {
        // The box was replaced and this session ended with it.
        leave("Done: you are signed out. Sign in with a user from the imported box.");
        return;
      }
      if (!("maxBytes" in data) && data.state !== "applying") {
        // Only the open part came back: this user is not signed in as ADMIN any more.
        dispatchEvent(new Event(SESSION_LOST));
        return;
      }
      setStatus(data);
    } catch (e) {
      setError((e as Error).message);
    }
  }, [leave]);

  useEffect(() => {
    load();
  }, [load, refresh]);

  // While a step runs the state is read every second, so that the page shows the step and notices the end.
  const running = status?.state === "applying" || status?.state === "staging" || working !== "";
  useEffect(() => {
    if (!running) return;
    const timer = setInterval(load, 1000);
    return () => clearInterval(timer);
  }, [running, load]);

  async function upload() {
    if (!file) return;
    setError("");
    setWorking("Uploading and checking the file");
    setProgress(0);
    try {
      const answer = await request("PUT", `${API}/import`, file, { "Content-Type": "application/zip" }, setProgress);
      if (answer.status === 401 || answer.status === 403) dispatchEvent(new Event(SESSION_LOST));
      if (answer.status !== 200) throw new Error(errorText(answer.status, answer.text));
      setFile(undefined);
      setPhrase("");
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setProgress(undefined);
      setWorking("");
      load();
    }
  }

  async function replace(path: "apply" | "rollback", typed: string) {
    setError("");
    setWorking(path === "apply" ? "Replacing this box" : "Going back");
    try {
      const answer = await request("POST", `${API}/import/${path}`, "{}", { "Content-Type": "application/json", "X-Confirm": typed });
      if (answer.status === 200) {
        leave(
          path === "apply"
            ? "Done: you are signed out. Sign in with a user from the imported box."
            : "Done, the previous box is back: you are signed out. Sign in with a user from it.",
        );
        return;
      }
      if (answer.status === 401 || answer.status === 403) {
        // The swap may have happened with this session ending: look before saying anything.
        await load();
      }
      throw new Error(errorText(answer.status, answer.text));
    } catch (e) {
      setError((e as Error).message);
      // A dropped connection can hide a swap that went through: the status says.
      await load();
    } finally {
      setWorking("");
    }
  }

  async function simple(label: string, method: string, path: string, headers: Record<string, string>) {
    setError("");
    setWorking(label);
    try {
      const answer = await request(method, `${API}/import/${path}`, method === "POST" ? "{}" : undefined, {
        ...(method === "POST" ? { "Content-Type": "application/json" } : {}),
        ...headers,
      });
      if (answer.status === 401 || answer.status === 403) dispatchEvent(new Event(SESSION_LOST));
      if (answer.status !== 200) throw new Error(errorText(answer.status, answer.text));
      setPhrase("");
      setBackPhrase("");
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setWorking("");
      load();
    }
  }

  const staged = status?.staged;
  const busyElsewhere = !!status?.busy && !working;
  const applying = status?.state === "applying";
  const locked = working !== "" || applying || busyElsewhere;
  const previous = status?.previous ?? [];

  return (
    <>
      <h2>Import a box</h2>
      <Warning
        title="Import replaces everything on this box."
        text="Requirements, users, service code, application tables and their data come from the file instead. The file is checked and restored beside the live database first; nothing changes until you confirm. Everybody is signed out afterwards, also you."
      />
      {error && <InlineNotification kind="error" lowContrast hideCloseButton title="Import:" subtitle={error} />}
      {status?.state === "failed" && status.error && !error && (
        <InlineNotification kind="error" lowContrast hideCloseButton title="The last step failed:" subtitle={status.error} />
      )}
      {busyElsewhere && <InlineLoading description={`Another operation is running here: ${status?.busy}. Try again when it is done.`} />}
      {(applying || status?.state === "staging") && <InlineLoading description={`${status?.step}...`} />}
      {working && <InlineLoading description={`${working}...${status?.step && applying ? ` ${status.step}` : ""}`} />}
      {progress !== undefined && (
        <ProgressBar label="Upload" value={Math.round(progress * 100)} max={100} helperText={`${Math.round(progress * 100)}%`} />
      )}

      {!staged && (
        <p className="filters">
          <FileUploaderButton
            labelText="Choose an export (.zip)"
            accept={[".zip"]}
            disableLabelChanges
            buttonKind="tertiary"
            onChange={(event: { target: { files: FileList | null } }) => setFile(event.target.files?.[0])}
            disabled={locked}
          />
          {file && (
            <span className="muted">
              {file.name}, {megabytes(file.size)}
            </span>
          )}
          <Button onClick={upload} disabled={!file || locked}>
            Upload and check
          </Button>
          {status?.maxBytes !== undefined && <span className="muted">Largest file: {megabytes(status.maxBytes)}.</span>}
          {status?.leftoverStagedDatabase && (
            <Button kind="ghost" size="sm" disabled={locked} onClick={() => simple("Removing the leftover copy", "POST", "cancel", {})}>
              Remove a staged copy left from before
            </Button>
          )}
        </p>
      )}

      {staged && (
        <>
          <p className="muted">
            Staged {when(staged.stagedAt)}, {megabytes(staged.bytes)} uploaded. It is restored and checked, and the live box is unchanged.
          </p>
          <Table size="sm">
            <TableHead>
              <TableRow>
                <TableHeader>What</TableHeader>
                <TableHeader>This box now</TableHeader>
                <TableHeader>The file</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {ROWS.map(([title, value]) => (
                <TableRow key={title}>
                  <TableCell>{title}</TableCell>
                  <TableCell>{value(staged.live)}</TableCell>
                  <TableCell>{value(staged.file)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <InlineNotification
            kind="error"
            lowContrast
            hideCloseButton
            title="This box will be replaced by the file."
            subtitle={`Everything in the left column is gone from here, except that the current database is kept (as the previous database, below) until the next import. Sessions are not in the file: everybody is signed out, and you sign in with a user from the file. While it runs (a few seconds, longer with many services) every request is answered "box is being replaced". Type "${PHRASE}" to enable the button.`}
          />
          <p className="filters">
            <TextInput
              id="import-phrase"
              labelText="Type the phrase to confirm"
              placeholder={PHRASE}
              value={phrase}
              onChange={(event) => setPhrase(event.target.value)}
              disabled={locked}
            />
            <Button kind="danger" disabled={phrase !== PHRASE || locked} onClick={() => replace("apply", phrase)}>
              Replace this box
            </Button>
            <Button kind="tertiary" disabled={locked} onClick={() => simple("Cancelling", "POST", "cancel", {})}>
              Cancel
            </Button>
          </p>
        </>
      )}

      <h2>Previous database</h2>
      {previous.length === 0 && <p className="muted">None. An import keeps the database it replaces.</p>}
      {previous.map((kept) => (
        <p key={kept.name}>
          {kept.name}, replaced {when(kept.replacedAt)}, {megabytes(kept.bytes)} of disk.
        </p>
      ))}
      {previous.length > 0 && (
        <p className="filters">
          <TextInput
            id="import-back-phrase"
            labelText={`Type "${PHRASE}" to go back or delete`}
            placeholder={PHRASE}
            value={backPhrase}
            onChange={(event) => setBackPhrase(event.target.value)}
            disabled={locked}
          />
          <Button kind="danger--tertiary" disabled={backPhrase !== PHRASE || locked} onClick={() => replace("rollback", backPhrase)}>
            Go back
          </Button>
          <Button
            kind="danger--ghost"
            disabled={backPhrase !== PHRASE || locked}
            onClick={() => simple("Deleting", "DELETE", "previous", { "X-Confirm": backPhrase })}
          >
            Delete
          </Button>
        </p>
      )}
    </>
  );
}
