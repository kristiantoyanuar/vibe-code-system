import { SideNavMenu, SideNavMenuItem } from "@carbon/react";
import { Fragment } from "react";
import type { MenuEntry } from "./api";
import { menuHash } from "./pages";

type Props = { entries: MenuEntry[]; hash: string; onChoose: () => void };

/**
 * The user's entries, in the order the server gives them. An entry's own module is a group that opens and closes;
 * its section is a heading inside. The module above is not shown, because the menu has no second level of groups.
 */
export function SideMenu({ entries, hash, onChoose }: Props) {
  const groups: { code: string; name: string; entries: MenuEntry[] }[] = [];
  const loose: MenuEntry[] = [];
  for (const entry of entries) {
    const module = entry.path.at(-1);
    if (!module) loose.push(entry);
    else if (groups.at(-1)?.code === module.code) groups.at(-1)!.entries.push(entry);
    else groups.push({ ...module, entries: [entry] });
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
            return (
              <Fragment key={entry.code}>
                {entry.section && entry.section !== group.entries[n - 1]?.section && (
                  <li className="menu-heading">{entry.section}</li>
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
