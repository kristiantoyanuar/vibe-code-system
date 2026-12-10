import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag } from "@carbon/react";
import { API, useApi, type User } from "./api";
import { Message, when } from "./ui";

/** The application's users, read-only. They are managed with the MCP user tools. */
export function Users({ refresh }: { refresh: number }) {
  const users = useApi<User[]>(`${API}/users`, refresh);
  if (!users.data) return <Message error={users.error} />;
  if (!users.data.length) return <Message empty="No users yet. Create one with the MCP tool user_save." />;

  return (
    <div className="pane">
      <Table size="sm">
        <TableHead>
          <TableRow>
            <TableHeader>User name</TableHeader>
            <TableHeader>Name</TableHeader>
            <TableHeader>Roles</TableHeader>
            <TableHeader>State</TableHeader>
            <TableHeader>Last sign-in</TableHeader>
            <TableHeader>Created</TableHeader>
          </TableRow>
        </TableHead>
        <TableBody>
          {users.data.map((user) => (
            <TableRow key={user.username}>
              <TableCell>{user.username}</TableCell>
              <TableCell>{user.displayName}</TableCell>
              <TableCell className="codes">
                {user.roles.length === 0 && <span className="muted">none</span>}
                {user.roles.map((role) =>
                  role === "ADMIN"
                    ? <Tag as="span" key={role} size="sm" type="purple">{role}</Tag>
                    : <Tag as="a" key={role} size="sm" type="blue" href={`#requirements/${role}`}>{role}</Tag>,
                )}
              </TableCell>
              <TableCell>
                {user.active ? "active" : <span className="muted">deactivated</span>}
                {user.locked && <div className="flag">locked after wrong passwords</div>}
                {user.mustChangePassword && <div className="muted">temporary password</div>}
              </TableCell>
              <TableCell>{user.lastLoginAt ? when(user.lastLoginAt) : <span className="muted">never</span>}</TableCell>
              <TableCell>{when(user.createdAt)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  );
}
