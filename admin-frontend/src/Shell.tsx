import { Archive, Branch, Code, Dashboard, Checkmark, DataBase, Flow, ListChecked, Locked, Logout, RecentlyViewed, Renew, UserMultiple } from "@carbon/icons-react";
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
import { useEffect, useState, type ReactNode } from "react";
import type { Me } from "./api";

export const TABS = {
  requirements: { title: "Requirements", icon: ListChecked },
  tracker: { title: "Tracker", icon: Dashboard },
  quality: { title: "Quality", icon: Checkmark },
  permissions: { title: "Permissions", icon: Locked },
  users: { title: "Users", icon: UserMultiple },
  datamodel: { title: "Data model", icon: DataBase },
  processes: { title: "Processes", icon: Flow },
  services: { title: "Services", icon: Code },
  changes: { title: "Changes", icon: RecentlyViewed },
  git: { title: "Git", icon: Branch },
  box: { title: "Box", icon: Archive },
};

export type Tab = keyof typeof TABS;

type Props = { current: Tab; user: Me; onRefresh: () => void; onSignOut: () => void; children: ReactNode };

/** Carbon's large breakpoint: from here the menu is beside the page, not over it. */
const WIDE = matchMedia("(min-width: 66rem)");
const REMEMBERED = "admin.menuCollapsed";

function useWide() {
  const [wide, setWide] = useState(WIDE.matches);
  useEffect(() => {
    const changed = () => setWide(WIDE.matches);
    WIDE.addEventListener("change", changed);
    return () => WIDE.removeEventListener("change", changed);
  }, []);
  return wide;
}

/** The frame around every tab: the dark header and the side menu, as in the main app. */
export function Shell({ current, user, onRefresh, onSignOut, children }: Props) {
  const wide = useWide();
  // On a narrow screen the menu opens over the page. On a wide one it is beside it, whole or only its icons.
  const [open, setOpen] = useState(false);
  const [collapsed, setCollapsed] = useState(() => localStorage.getItem(REMEMBERED) === "true");
  const rail = wide && collapsed;
  const expanded = !wide && open;
  const close = () => setOpen(false);
  const toggle = () => {
    if (!wide) return setOpen(!open);
    setCollapsed(!collapsed);
    localStorage.setItem(REMEMBERED, String(!collapsed));
  };

  return (
    <>
      <Theme theme="g100">
        <Header aria-label="Veridia HQ">
          {/* The address names the tab, so the link moves the focus without changing it. */}
          <SkipToContent onClick={(e) => (e.preventDefault(), document.getElementById("main-content")?.focus())} />
          <HeaderMenuButton
            aria-label={wide ? (collapsed ? "Expand menu" : "Collapse menu") : open ? "Close menu" : "Open menu"}
            isCollapsible
            onClick={toggle}
            isActive={expanded}
            aria-expanded={wide ? !collapsed : open}
          />
          <HeaderName href="#" prefix="Veridia">HQ</HeaderName>
          <HeaderGlobalBar>
            <HeaderGlobalAction aria-label="Refresh" tooltipAlignment="end" onClick={onRefresh}>
              <Renew size={20} />
            </HeaderGlobalAction>
            <span className="header-user">{user.displayName}</span>
            <HeaderGlobalAction aria-label="Sign out" tooltipAlignment="end" onClick={onSignOut}>
              <Logout size={20} />
            </HeaderGlobalAction>
          </HeaderGlobalBar>
        </Header>
      </Theme>
      {/* Collapsed, the menu is Carbon's rail: pointing at it or tabbing into it shows the names. */}
      <SideNav aria-label="Menu" isRail={rail} expanded={expanded} onSideNavBlur={close} onOverlayClick={close} href="#main-content">
        <SideNavItems>
          {Object.entries(TABS).map(([key, { title, icon }]) => (
            <SideNavLink
              key={key}
              renderIcon={icon}
              href={`#${key}`}
              isActive={key === current}
              // On a narrow screen the menu lies over the tab that was just chosen.
              onClick={close}
            >
              {title}
            </SideNavLink>
          ))}
        </SideNavItems>
      </SideNav>
      <Content id="main-content" className={rail ? "beside-rail" : ""} tabIndex={-1}>{children}</Content>
    </>
  );
}
