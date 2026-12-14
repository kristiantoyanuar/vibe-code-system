import { Tag, Tile } from "@carbon/react";
import type { MenuEntry } from "./api";
import { PageView } from "./PageView";
import type { Params } from "./screenData";

// A menu entry has no route params. Keep the reference stable across session and menu refreshes.
const EMPTY_PARAMS: Params = {};

/** The page of a menu entry: its screen if it has one, else a placeholder that says what the entry is for. */
export function MenuPage({ entry }: { entry: MenuEntry | undefined }) {
  if (!entry) {
    return (
      <>
        <h1 className="page-title">Not available</h1>
        <p>This page does not exist, or your roles do not include it.</p>
      </>
    );
  }
  if (entry.screen) return <PageView name={entry.screen} params={EMPTY_PARAMS} />;
  return (
    <>
      <h1 className="page-title">{entry.title}</h1>
      <Tile className="page-tile">
        <h2 className="page-subtitle">This screen is not built yet</h2>
        {entry.requirements.map((code) => (
          <Tag key={code} type="gray">
            {code}
          </Tag>
        ))}
      </Tile>
    </>
  );
}
