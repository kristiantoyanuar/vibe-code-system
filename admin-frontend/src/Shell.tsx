import { Document, Email as Mail, Book, Catalog, Collaborate, Help, List, Password, TaskView, PlayOutline, Flag, Archive, Branch, Code, Dashboard, Screen, Checkmark, Home, DataBase, Flow, ListChecked, Locked, Logout, RecentlyViewed, Renew, UserMultiple } from "@carbon/icons-react";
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
  overview: { title: "Overview", icon: Home },
  requirements: { title: "Requirements", icon: ListChecked },
  tracker: { title: "Requirements: board", icon: Dashboard },
  quality: { title: "Coverage", icon: Checkmark },
  permissions: { title: "Roles & permissions", icon: Locked },
  specification: { title: "Specification", icon: Book },
  documents: { title: "Documents", icon: Document },
  guide: { title: "User guide", icon: Help },
  reference: { title: "Technical reference", icon: Catalog },
  cases: { title: "Test cases", icon: TaskView },
  suites: { title: "Suites", icon: Collaborate },
  runs: { title: "Runs", icon: PlayOutline },
  releases: { title: "Releases", icon: Flag },
  users: { title: "Users", icon: UserMultiple },
  datamodel: { title: "Data model", icon: DataBase },
  processes: { title: "Processes", icon: Flow },
  services: { title: "Services", icon: Code },
  screens: { title: "Screens", icon: Screen },
  menus: { title: "Menus", icon: List },
  changes: { title: "Changes", icon: RecentlyViewed },
  git: { title: "Git", icon: Branch },
  email: { title: "Email", icon: Mail },
  access: { title: "MCP access", icon: Password },
  box: { title: "Box", icon: Archive },
};

export type Tab = keyof typeof TABS;

/** One page of requirements seen two ways: the tree and the board of how far they are built. */
export const VIEWS: { tab: Tab; label: string }[] = [
  { tab: "requirements", label: "Tree" },
  { tab: "tracker", label: "Board" },
];
const inViews = (tab: Tab) => VIEWS.some((v) => v.tab === tab);

/** The menu's sections, in the order a product owner asks: what is wanted, how it is built, what happened, who and where. */
export const GROUPS: { title: string; tabs: Tab[] }[] = [
  { title: "Product", tabs: ["overview", "requirements", "permissions", "releases"] },
  { title: "Build", tabs: ["datamodel", "processes", "services", "screens", "menus"] },
  { title: "Test", tabs: ["quality", "cases", "suites", "runs"] },
  { title: "Docs", tabs: ["documents", "specification", "guide", "reference"] },
  { title: "Activity", tabs: ["changes", "git"] },
  { title: "Settings", tabs: ["users", "email", "access", "box"] },
];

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
          <HeaderName href="#overview" prefix="Veridia">HQ</HeaderName>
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
          {GROUPS.map(({ title, tabs }) => (
            <li key={title} className="menu-group" role="presentation">
              <div className="menu-group__title" aria-hidden="true">{title}</div>
              <ul role="group" aria-label={title}>
                {tabs.map((key) => (
                  <SideNavLink
                    key={key}
                    renderIcon={TABS[key].icon}
                    href={`#${key}`}
                    isActive={key === current || (key === "requirements" && inViews(current))}
                    // On a narrow screen the menu lies over the tab that was just chosen.
                    onClick={close}
                  >
                    {TABS[key].title}
                  </SideNavLink>
                ))}
              </ul>
            </li>
          ))}
        </SideNavItems>
      </SideNav>
      <Content id="main-content" className={rail ? "beside-rail" : ""} tabIndex={-1}>{children}</Content>
    </>
  );
}
