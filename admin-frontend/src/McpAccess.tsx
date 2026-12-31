import {
  Button, Checkbox, InlineNotification, NumberInput, Select, SelectItem, Table, TableBody, TableCell, TableHead,
  TableHeader, TableRow, Tag, TextInput,
} from "@carbon/react";
import { useState } from "react";
import { API, send, useApi } from "./api";
import { Message, Warning, when } from "./ui";

type User = { username: string; displayName: string; active: boolean; admin: boolean; setting: string | null; level: string; lastUsedAt: string | null };
type Token = { id: number; username: string; name: string; createdAt: string; expiresAt: string; lastUsedAt: string | null; revokedAt: string | null; current: boolean };
type Overview = {
  tokenSignIn: boolean;
  oauthSignIn: boolean;
  oauthAvailable: boolean;
  externalIssuer: boolean;
  clients: { id: string; name: string; on: boolean }[];
  users: User[];
  tokens: Token[];
};
type Event = { at: string; actor: string; kind: string; username: string | null; detail: string };

const LEVELS: Record<string, string> = { none: "No access", read: "Read only", full: "Full" };
const ago = (value: string | null) => (value ? when(value) : "never");
const PATH = `${API}/mcp-access`;

const Head = ({ columns }: { columns: string[] }) => (
  <TableHead><TableRow>{columns.map((h) => <TableHeader key={h}>{h}</TableHeader>)}</TableRow></TableHead>
);

/**
 * Who may use MCP and how they sign in (docs/mcp-access-design.md). One of the two places the admin app changes
 * something: these settings answer only here, so an MCP client cannot change its own access.
 */
export function McpAccess({ refresh }: { refresh: number }) {
  const [changed, setChanged] = useState(0);
  const overview = useApi<Overview>(PATH, refresh + changed);
  const events = useApi<Event[]>(`${PATH}/events`, refresh + changed);
  const [problem, setProblem] = useState("");
  const [created, setCreated] = useState("");
  const [form, setForm] = useState({ username: "", name: "", days: 90 });

  async function change<T>(work: () => Promise<T>) {
    setProblem("");
    try {
      return await work();
    } catch (error) {
      setProblem((error as Error).message);
      return undefined;
    } finally {
      setChanged((n) => n + 1);
    }
  }

  const data = overview.data;
  if (!data) return <Message error={overview.error} />;

  const settings = (next: Partial<{ tokenSignIn: boolean; oauthSignIn: boolean; oauthClients: string[] }>) =>
    change(() => send("PUT", `${PATH}/settings`, {
      tokenSignIn: data.tokenSignIn,
      oauthSignIn: data.oauthSignIn,
      oauthClients: data.clients.filter((c) => c.on).map((c) => c.id),
      ...next,
    }));
  const may = data.users.filter((u) => u.level !== "none");

  return (
    <div className="pane">
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title="Not changed:" subtitle={problem} />}
      <p>Server address: <code>{location.origin}/mcp</code></p>

      <h2>Sign-in</h2>
      <Checkbox id="token-sign-in" labelText="Access tokens" checked={data.tokenSignIn}
        onChange={(_, { checked }) => settings({ tokenSignIn: checked })} />
      <Checkbox id="oauth-sign-in" labelText="OAuth" checked={data.oauthSignIn}
        onChange={(_, { checked }) => settings({ oauthSignIn: checked })} />
      {!data.oauthAvailable && !data.externalIssuer && <p className="muted">No OAuth issuer is set up on this box, so only tokens work.</p>}
      <p>Applications that may sign in with OAuth:</p>
      {data.clients.map((client) => (
        <Checkbox key={client.id} id={`client-${client.id}`} labelText={client.name} checked={client.on}
          onChange={(_, { checked }) => settings({
            oauthClients: data.clients.filter((c) => (c.id === client.id ? checked : c.on)).map((c) => c.id),
          })} />
      ))}

      <h2>Users</h2>
      <Table size="sm">
        <Head columns={["User", "Access", "Last used"]} />
        <TableBody>
          {data.users.map((u) => (
            <TableRow key={u.username}>
              <TableCell>
                {u.displayName} <span className="muted">{u.username}</span>
                {u.admin && <> <Tag as="span" size="sm">ADMIN</Tag></>}
                {!u.active && <> <Tag as="span" size="sm" type="red">inactive</Tag></>}
              </TableCell>
              <TableCell>
                <Select id={`level-${u.username}`} size="sm" labelText={`Access of ${u.username}`} hideLabel value={u.setting ?? ""}
                  onChange={(e) => change(() => send("PUT", `${PATH}/users/${encodeURIComponent(u.username)}`, { level: e.target.value || null }))}>
                  <SelectItem value="" text={`Default (${u.admin ? "full" : "no access"})`} />
                  <SelectItem value="none" text={LEVELS.none} />
                  <SelectItem value="read" text={LEVELS.read} />
                  {u.admin && <SelectItem value="full" text={LEVELS.full} />}
                </Select>
                <span className="muted">Now: {LEVELS[u.level]}</span>
              </TableCell>
              <TableCell>{ago(u.lastUsedAt)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>

      <h2>Access tokens</h2>
      {created && (
        <>
          <Warning title="Copy this token now." text="It is shown once; only its hash is kept." />
          <p><code>{created}</code> <Button kind="ghost" size="sm" onClick={() => setCreated("")}>I have copied it</Button></p>
        </>
      )}
      <form className="filters" onSubmit={async (e) => {
        e.preventDefault();
        const answer = await change(() => send<{ token: string }>("POST", `${PATH}/tokens`, form));
        if (answer) {
          setCreated(answer.token);
          setForm({ ...form, name: "" });
        }
      }}>
        <Select id="token-user" size="sm" labelText="User" value={form.username} onChange={(e) => setForm({ ...form, username: e.target.value })}>
          <SelectItem value="" text="Choose a user" />
          {may.map((u) => <SelectItem key={u.username} value={u.username} text={u.username} />)}
        </Select>
        <TextInput id="token-name" size="sm" labelText="Name, such as the machine" maxLength={100} value={form.name}
          onChange={(e) => setForm({ ...form, name: e.target.value })} />
        <NumberInput id="token-days" size="sm" label="Days" min={1} max={365} value={form.days}
          onChange={(_, { value }) => setForm({ ...form, days: Number(value) })} />
        <Button type="submit" size="sm" disabled={!form.username || !form.name.trim()}>Create token</Button>
      </form>
      {!data.tokens.length ? <p className="muted">No tokens yet.</p> : (
        <Table size="sm">
          <Head columns={["Token", "User", "Created", "Expires", "Last used", ""]} />
          <TableBody>
            {data.tokens.map((t) => (
              <TableRow key={t.id}>
                <TableCell>{t.name}</TableCell>
                <TableCell>{t.username}</TableCell>
                <TableCell>{when(t.createdAt)}</TableCell>
                <TableCell>{when(t.expiresAt)}</TableCell>
                <TableCell>{ago(t.lastUsedAt)}</TableCell>
                <TableCell>
                  {t.current
                    ? <Button kind="danger--ghost" size="sm" onClick={() => {
                        if (confirm(`Revoke the token "${t.name}" of ${t.username}? It stops working at once.`)) {
                          change(() => send("POST", `${PATH}/tokens/${t.id}/revoke`, {}));
                        }
                      }}>Revoke</Button>
                    : <span className="muted">{t.revokedAt ? "revoked" : "expired"}</span>}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      <h2>Record of changes</h2>
      {!events.data ? <Message error={events.error} /> : !events.data.length ? <p className="muted">None yet.</p> : (
        <Table size="sm">
          <Head columns={["When", "By", "User", "What"]} />
          <TableBody>
            {events.data.map((e, i) => (
              <TableRow key={i}>
                <TableCell>{when(e.at)}</TableCell><TableCell>{e.actor}</TableCell><TableCell>{e.username}</TableCell><TableCell>{e.detail}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </div>
  );
}
