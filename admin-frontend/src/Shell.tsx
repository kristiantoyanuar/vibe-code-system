import { Code, DataBase, Flow, ListChecked, Locked, RecentlyViewed, Renew, UserMultiple } from "@carbon/icons-react";
import {
  Content,
  Header,
  HeaderGlobalAction,
  HeaderGlobalBar,
  HeaderMenuButton,
  HeaderName,
  SideNav,
  SideNavItems,
  SideNavLink,
  SkipToContent,
  Theme,
} from "@carbon/react";
import { useState, type ReactNode } from "react";

export const TABS = {
  requirements: { title: "Requirements", icon: ListChecked },
  permissions: { title: "Permissions", icon: Locked },
  users: { title: "Users", icon: UserMultiple },
  datamodel: { title: "Data model", icon: DataBase },
  processes: { title: "Processes", icon: Flow },
  services: { title: "Services", icon: Code },
  changes: { title: "Changes", icon: RecentlyViewed },
};

export type Tab = keyof typeof TABS;

type Props = { current: Tab; onRefresh: () => void; children: ReactNode };

/** The frame around every tab: the dark header and the side menu, as in the main app. */
export function Shell({ current, onRefresh, children }: Props) {
  const [expanded, setExpanded] = useState(false);
  const toggle = () => setExpanded((open) => !open);

  return (
    <>
      <Theme theme="g100">
        <Header aria-label="Super Engineer Admin">
          {/* The address names the tab, so the link moves the focus without changing it. */}
          <SkipToContent onClick={(e) => (e.preventDefault(), document.getElementById("main-content")?.focus())} />
          <HeaderMenuButton
            aria-label={expanded ? "Close menu" : "Open menu"}
            onClick={toggle}
            isActive={expanded}
            aria-expanded={expanded}
          />
          <HeaderName href="#" prefix="Super Engineer">Admin</HeaderName>
          <HeaderGlobalBar>
            <HeaderGlobalAction aria-label="Refresh" tooltipAlignment="end" onClick={onRefresh}>
              <Renew size={20} />
            </HeaderGlobalAction>
          </HeaderGlobalBar>
        </Header>
      </Theme>
      <SideNav aria-label="Menu" expanded={expanded} onSideNavBlur={toggle} onOverlayClick={toggle} href="#main-content">
        <SideNavItems>
          {Object.entries(TABS).map(([key, { title, icon }]) => (
            <SideNavLink
              key={key}
              renderIcon={icon}
              href={`#${key}`}
              isActive={key === current}
              // On a narrow screen the menu lies over the tab that was just chosen.
              onClick={() => expanded && toggle()}
            >
              {title}
            </SideNavLink>
          ))}
        </SideNavItems>
      </SideNav>
      <Content id="main-content" tabIndex={-1}>{children}</Content>
    </>
  );
}
