import { Tag, Tile } from "@carbon/react";
import { useEffect, useState } from "react";
import { roles, type Me } from "./api";

export function Home({ user }: { user: Me }) {
  const [titles, setTitles] = useState(new Map<string, string>());

  // Titles are a convenience: without them the codes are shown.
  useEffect(() => {
    roles().then(
      (all) => setTitles(new Map(all.map((role) => [role.code, role.title]))),
      () => {},
    );
  }, []);

  return (
    <>
      <h1 className="page-title">Welcome, {user.displayName}</h1>
      <Tile className="page-tile">
        <h2 className="page-subtitle">Your roles</h2>
        {user.roles.length === 0 ? (
          <p>You have no role yet.</p>
        ) : (
          user.roles.map((code) => (
            <Tag key={code} type="blue" title={code}>
              {titles.get(code) ?? code}
            </Tag>
          ))
        )}
      </Tile>
    </>
  );
}
