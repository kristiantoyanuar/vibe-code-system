import { SideNavMenu, SideNavMenuItem } from "@carbon/react";
import { Fragment } from "react";
import type { MenuEntry } from "./api";
import { menuHash } from "./pages";

type Props = { entries: MenuEntry[]; hash: string; onChoose: () => void };

/**
 * The user's entries, in the order the server gives them. A top module is a group that opens and closes; a module
 * under it is a heading inside, because the menu has no second level of groups.
 */
export function SideMenu({ entries, hash, onChoose }: Props) {
  const groups: { code: string; name: string; entries: MenuEntry[] }[] = [];
  const loose: MenuEntry[] = [];
  for (const entry of entries) {
    const top = entry.path[0];
    if (!top) loose.push(entry);
    else if (groups.at(-1)?.code === top.code) groups.at(-1)!.entries.push(entry);
    else groups.push({ ...top, entries: [entry] });
  }

  const item = (entry: MenuEntry) => (
    <SideNavMenuItem
      key={entry.code}
      href={menuHash(entry.code)}
      isActive={hash === menuHash(entry.code)}
      onClick={onChoose}
    >
      {entry.title}
    </SideNavMenuItem>
  );

  return (
    <>
      {loose.map(item)}
      {groups.map((group) => (
        <SideNavMenu key={group.code} title={group.name} defaultExpanded>
          {group.entries.map((entry, n) => {
            const under = entry.path[1];
            return (
              <Fragment key={entry.code}>
                {under && under.code !== group.entries[n - 1]?.path[1]?.code && (
                  <li className="menu-heading">{under.name}</li>
                )}
                {item(entry)}
              </Fragment>
            );
          })}
        </SideNavMenu>
      ))}
    </>
  );
}
