import {
  Button, InlineNotification, PasswordInput, Select, SelectItem, Table, TableBody, TableCell, TableHead, TableHeader,
  TableRow, TextInput,
} from "@carbon/react";
import { useState } from "react";
import { API, send, useApi } from "./api";
import { Message, Warning, when } from "./ui";

type Settings = { host: string; port: number; security: string; username: string; senderName: string; senderAddress: string };
type Version = { version: number; settings: Settings; reason: string; changedBy: string | null; createdAt: string };
type Overview = { settings: Settings; passwordSet: boolean; problem?: string; sending: boolean; queued: number; versions: Version[] };
type Sent = { id: number; to: string; subject: string; source: string; state: string; attempts: number; lastError: string | null; createdAt: string };

const PATH = `${API}/mail`;

/** Gmail's server never changes, so its form asks only for the account. Every other server is filled in by hand. */
const GMAIL = { host: "smtp.gmail.com", port: "587", security: "starttls" };

const Head = ({ columns }: { columns: string[] }) => (
  <TableHead><TableRow>{columns.map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
);

/** The outgoing (no-reply) mail server. The password goes in and is never shown. */
export function Email({ refresh }: { refresh: number }) {
  const [changed, setChanged] = useState(0);
  const overview = useApi<Overview>(`${PATH}/settings`, refresh + changed);
  const log = useApi<Sent[]>(`${PATH}/log?limit=20`, refresh + changed);
  const [saved, setSaved] = useState("");

  const data = overview.data;
  if (!data) return <Message error={overview.error} />;

  return (
    <div className="pane">
      {data.problem && <Warning title="The stored password cannot be used." text={data.problem} />}
      <p>
        {data.sending ? "Mail is being sent." : "Mail is not set up: nothing is sent."}
        {data.queued > 0 && ` ${data.queued} waiting.`}
      </p>
      {saved && <InlineNotification kind="success" lowContrast title={saved} onCloseButtonClick={() => setSaved("")} />}
      {/* Drawn anew after a save, so that the form shows what is stored. */}
      <Form key={data.versions[0]?.version ?? 0} data={data} onSaved={(note) => { setSaved(note); setChanged((n) => n + 1); }} />
      <TestMessage sending={data.sending} onSent={() => setChanged((n) => n + 1)} />

      <h2>Recent messages</h2>
      {!log.data ? <Message error={log.error} /> : !log.data.length ? <p className="muted">None yet.</p> : (
        <Table size="sm">
          <Head columns={["When", "To", "Subject", "From", "State", "Last error"]} />
          <TableBody>
            {log.data.map((m) => (
              <TableRow key={m.id}>
                <TableCell>{when(m.createdAt)}</TableCell>
                <TableCell>{m.to}</TableCell>
                <TableCell>{m.subject}</TableCell>
                <TableCell>{m.source}</TableCell>
                <TableCell>{m.state}{m.attempts > 1 && ` (${m.attempts} tries)`}</TableCell>
                <TableCell>{m.lastError}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      <h2>Record of changes</h2>
      {!data.versions.length ? <p className="muted">None yet.</p> : (
        <Table size="sm">
          <Head columns={["When", "By", "Reason", "Server", "User", "Sender"]} />
          <TableBody>
            {data.versions.map((v) => (
              <TableRow key={v.version}>
                <TableCell>{when(v.createdAt)}</TableCell>
                <TableCell>{v.changedBy}</TableCell>
                <TableCell>{v.reason}</TableCell>
                <TableCell>{v.settings.host ? `${v.settings.host}:${v.settings.port}` : "off"}</TableCell>
                <TableCell>{v.settings.username}</TableCell>
                <TableCell>{v.settings.senderAddress}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </div>
  );
}

function Form({ data, onSaved }: { data: Overview; onSaved: (note: string) => void }) {
  const stored = data.settings;
  const [form, setForm] = useState({ ...stored, port: String(stored.port), password: "", reason: "" });
  const [gmail, setGmail] = useState(stored.host === GMAIL.host);
  const [problem, setProblem] = useState("");
  const [busy, setBusy] = useState(false);
  const set = (name: keyof typeof form) => (e: { target: { value: string } }) => setForm((f) => ({ ...f, [name]: e.target.value }));
  // The server forgets the password when it would go somewhere else.
  const moved = form.host.trim() !== stored.host || Number(form.port) !== stored.port
    || form.security !== stored.security || form.username.trim() !== stored.username;
  function choose(value: string) {
    setGmail(value === "gmail");
    if (value === "gmail") setForm((f) => ({ ...f, ...GMAIL }));
    // Back to what is stored, or to empty if that is Gmail.
    else setForm((f) => ({ ...f, host: stored.host === GMAIL.host ? "" : stored.host, port: String(stored.port), security: stored.security }));
  }
  const portOk = /^\d+$/.test(form.port) && Number(form.port) >= 1 && Number(form.port) <= 65535;

  async function save(e: { preventDefault: () => void }) {
    e.preventDefault();
    setProblem("");
    setBusy(true);
    const { password, reason, port, ...rest } = form;
    try {
      const answer = await send<{ note?: string }>("POST", `${PATH}/settings`, {
        ...rest,
        port: Number(port),
        // Left out, the stored one stays. Google shows an app password in groups of four, with spaces.
        ...(password && { password: gmail ? password.replace(/\s/g, "") : password }),
        reason: reason.trim() || "changed on the Email page",
      });
      onSaved(answer.note ? `Saved. Note: ${answer.note}` : "Saved.");
    } catch (error) {
      setProblem((error as Error).message);
      setBusy(false);
    }
  }

  return (
    <form className="settings-form" onSubmit={save} autoComplete="off">
      <h2>Mail server</h2>
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title="Not saved:" subtitle={problem} />}
      <Select id="mail-kind" labelText="Kind" value={gmail ? "gmail" : "server"} onChange={(e) => choose(e.target.value)}
        helperText={gmail ? "Needs 2-Step Verification on the Google account, and an app password." : undefined}>
        <SelectItem value="server" text="Mail server" />
        <SelectItem value="gmail" text="Gmail" />
      </Select>
      {!gmail && (
        <>
          <TextInput id="mail-host" labelText="SMTP server" helperText="Empty switches sending off." value={form.host} onChange={set("host")} />
          <TextInput id="mail-port" labelText="Port" inputMode="numeric" value={form.port} onChange={set("port")}
            invalid={!portOk} invalidText="A number from 1 to 65535" />
          <Select id="mail-security" labelText="Security" value={form.security} onChange={set("security")}>
            <SelectItem value="starttls" text="STARTTLS (usually port 587)" />
            <SelectItem value="tls" text="TLS (usually port 465)" />
            <SelectItem value="none" text="None (only without a user)" />
          </Select>
        </>
      )}
      <TextInput id="mail-username" labelText={gmail ? "Gmail address" : "User"} autoComplete="off" value={form.username} onChange={set("username")} />
      <PasswordInput id="mail-password" labelText={gmail ? "App password" : "Password or API key"} autoComplete="new-password" value={form.password} onChange={set("password")}
        helperText={data.passwordSet ? "One is stored. Leave empty to keep it." : "None is stored."} />
      {data.passwordSet && moved && !form.password && (
        <Warning title="Enter the password again." text="The server or user changed, so the stored one will be removed." />
      )}
      <TextInput id="mail-sender" labelText="Sender address" type="email" value={form.senderAddress} onChange={set("senderAddress")}
        helperText={gmail ? "The Gmail address, or an alias set up in Gmail." : undefined} />
      <TextInput id="mail-sender-name" labelText="Sender name" maxLength={100} value={form.senderName} onChange={set("senderName")} />
      <TextInput id="mail-reason" labelText="Reason for the change (optional)" value={form.reason} onChange={set("reason")} />
      <Button type="submit" size="md" disabled={busy || !portOk}>Save</Button>
    </form>
  );
}

function TestMessage({ sending, onSent }: { sending: boolean; onSent: () => void }) {
  const [to, setTo] = useState("");
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<{ sent: boolean; error?: string | null }>();

  async function test(e: { preventDefault: () => void }) {
    e.preventDefault();
    setBusy(true);
    setResult(undefined);
    try {
      setResult(await send<{ sent: boolean; error: string | null }>("POST", `${PATH}/test`, { to: to.trim() }));
    } catch (error) {
      setResult({ sent: false, error: (error as Error).message });
    } finally {
      setBusy(false);
      onSent();
    }
  }

  return (
    <form className="settings-form" onSubmit={test}>
      <h2>Test message</h2>
      <TextInput id="mail-test-to" labelText="Send to" type="email" helperText="Uses the saved settings."
        value={to} onChange={(e) => setTo(e.target.value)} />
      {result && (result.sent
        ? <InlineNotification kind="success" lowContrast hideCloseButton title="The mail server accepted it." subtitle="Check that it arrived." />
        : <InlineNotification kind="error" lowContrast hideCloseButton title="Not sent:" subtitle={result.error ?? ""} />)}
      <Button type="submit" size="md" kind="tertiary" disabled={busy || !sending || !to.trim()}>
        {busy ? "Sending..." : "Send test"}
      </Button>
    </form>
  );
}
