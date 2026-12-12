import { ContentSwitcher, Switch } from "@carbon/react";
import { VIEWS, type Tab } from "./Shell";

/** What a filter means in every view, so it follows you when you switch. */
const SHARED = ["module", "release", "priority", "text", "lens", "type"];

type Props = { current: Tab; selected?: string; params: URLSearchParams };

/** Tree, Board and Tests are one place: the same requirements, the same narrowing, a different question. */
export function RequirementViews({ current, selected, params }: Props) {
  const go = (tab: string) => {
    const carried = new URLSearchParams();
    SHARED.forEach((key) => params.get(key) && carried.set(key, params.get(key)!));
    location.hash = `#${tab}${selected ? `/${selected}` : ""}${carried.size ? `?${carried}` : ""}`;
  };
  return (
    <ContentSwitcher
      className="requirement-views"
      size="sm"
      aria-label="View of the requirements"
      selectedIndex={VIEWS.findIndex((v) => v.tab === current)}
      onChange={({ name }) => go(String(name))}
    >
      {VIEWS.map((view) => <Switch key={view.tab} name={view.tab} text={view.label} />)}
    </ContentSwitcher>
  );
}
