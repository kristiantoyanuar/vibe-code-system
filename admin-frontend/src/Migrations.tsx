import { API, type ImplementationLink, type Migration, useApi } from "./api";
import { Codes } from "./Implementations";
import { Message, when } from "./ui";

/** The applied database migrations, newest first, with what each implements. */
export function Migrations({ refresh }: { refresh: number }) {
  const migrations = useApi<Migration[]>(`${API}/db/migrations`, refresh);
  const links = useApi<ImplementationLink[]>(`${API}/implementations?kind=migration`, refresh);
  if (!migrations.data || !links.data) return <Message error={migrations.error ?? links.error} />;
  if (!migrations.data.length) return <Message empty="No migration has been applied yet." />;

  return (
    <ul className="changes">
      {[...migrations.data].reverse().map((m) => (
        <li key={m.number}>
          <b>{m.number} {m.name}</b> <span className="muted">{when(m.applied_at)}</span>
          <div className="text">{m.note}</div>
          <Codes links={links.data!.filter((link) => link.version === m.number)} />
        </li>
      ))}
    </ul>
  );
}
