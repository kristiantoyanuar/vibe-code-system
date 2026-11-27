import { Home as HomeIcon, Logout, Password, UserAvatar } from "@carbon/icons-react";
import {
  Content,
  Header,
  HeaderGlobalAction,
  HeaderGlobalBar,
  HeaderMenuButton,
  HeaderName,
  HeaderPanel,
  SideNav,
  SideNavItems,
  SideNavLink,
  SkipToContent,
  Switcher,
  SwitcherDivider,
  SwitcherItem,
  Theme,
} from "@carbon/react";
import { useEffect, useState, type ReactNode } from "react";
import type { Me } from "./api";
import type { Page } from "./pages";
import { pages } from "./pages";

type Props = { user: Me; page: Page; onSignOut: () => void; children: ReactNode };

/** The frame around every page of a signed-in user. */
export function Shell({ user, page, onSignOut, children }: Props) {
  const [userMenu, setUserMenu] = useState(false);
  // Not Carbon's HeaderContainer: it rebuilds everything inside on each change, which empties the page's fields.
  const [isSideNavExpanded, setSideNavExpanded] = useState(false);
  const onClickSideNavExpand = () => setSideNavExpanded((open) => !open);

  // Choosing a page closes the user menu.
  useEffect(() => setUserMenu(false), [page]);

  return (
    <>
      <Theme theme="g100">
        <Header aria-label="Super Engineer">
          {/* The address names the page, so the link moves the focus without changing it. */}
          <SkipToContent
            onClick={(e) => (e.preventDefault(), document.getElementById("main-content")?.focus())}
          />
          <HeaderMenuButton
            aria-label={isSideNavExpanded ? "Close menu" : "Open menu"}
            onClick={onClickSideNavExpand}
            isActive={isSideNavExpanded}
            aria-expanded={isSideNavExpanded}
          />
          <HeaderName href="#" prefix="">
            Super Engineer
          </HeaderName>
          <HeaderGlobalBar>
            <span className="header-user">{user.displayName}</span>
            <HeaderGlobalAction
              aria-label="Your account"
              aria-expanded={userMenu}
              isActive={userMenu}
              tooltipAlignment="end"
              onClick={() => setUserMenu((open) => !open)}
            >
              <UserAvatar size={20} />
            </HeaderGlobalAction>
          </HeaderGlobalBar>
          <HeaderPanel aria-label="Your account" expanded={userMenu}>
            {userMenu && (
              <Switcher aria-label="Your account" expanded={userMenu}>
                <li className="account">
                  <strong>{user.displayName}</strong>
                  <span>{user.username}</span>
                </li>
                <SwitcherDivider />
                <SwitcherItem aria-label="Change password" href="#password">
                  <Password /> Change password
                </SwitcherItem>
                <SwitcherItem aria-label="Sign out" href="#" onClick={(e) => (e.preventDefault(), onSignOut())}>
                  <Logout /> Sign out
                </SwitcherItem>
              </Switcher>
            )}
          </HeaderPanel>
        </Header>
      </Theme>
      <SideNav
        aria-label="Menu"
        expanded={isSideNavExpanded}
        onSideNavBlur={onClickSideNavExpand}
        onOverlayClick={onClickSideNavExpand}
        href="#main-content"
      >
        <SideNavItems>
          <SideNavLink
            renderIcon={HomeIcon}
            href="#"
            isActive={page === pages.home}
            // On a narrow screen the menu lies over the page that was just chosen.
            onClick={() => isSideNavExpanded && onClickSideNavExpand()}
          >
            Home
          </SideNavLink>
        </SideNavItems>
      </SideNav>
      <Content id="main-content" tabIndex={-1}>{children}</Content>
    </>
  );
}
