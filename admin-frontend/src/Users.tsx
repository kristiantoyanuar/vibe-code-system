import { useApi, type User } from "./api";
import { Message, when } from "./ui";

/** The application's users, read-only. They are managed with the MCP user tools. */
export function Users({ refresh }: { refresh: number }) {
  const users = useApi<User[]>("/api/users", refresh);
  if (!users.data) return <Message error={users.error} />;
  if (!users.data.length) return <Message empty="No users yet. Create one with the MCP tool user_save." />;

  return (
    <div className="pane">
      <table className="matrix">
        <thead>
          <tr>
            <th>User name</th>
            <th>Name</th>
            <th>Roles</th>
            <th>State</th>
            <th>Last sign-in</th>
            <th>Created</th>
          </tr>
        </thead>
        <tbody>
          {users.data.map((user) => (
            <tr key={user.username}>
              <td>{user.username}</td>
              <td>{user.displayName}</td>
              <td className="codes">
                {user.roles.length === 0 && <span className="muted">none</span>}
                {user.roles.map((role) =>
                  role === "ADMIN"
                    ? <span key={role} className="tag">{role}</span>
                    : <a key={role} className="tag" href={`#requirements/${role}`}>{role}</a>,
                )}
              </td>
              <td>
                {user.active ? "active" : <span className="muted">deactivated</span>}
                {user.locked && <div className="flag">locked after wrong passwords</div>}
                {user.mustChangePassword && <div className="muted">temporary password</div>}
              </td>
              <td>{user.lastLoginAt ? when(user.lastLoginAt) : <span className="muted">never</span>}</td>
              <td>{when(user.createdAt)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
