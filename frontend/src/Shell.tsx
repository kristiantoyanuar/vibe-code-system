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
import { appearance, imageUrl, themeOn } from "./appearance";
import type { Me, MenuEntry } from "./api";
import { HeaderScreen } from "./HeaderScreen";
import { pages } from "./pages";
import { SideMenu } from "./SideMenu";

type Props = {
  user: Me;
  hash: string;
  menu: MenuEntry[];
  /** The screens shown in the header. */
  headerScreens: string[];
  onSignOut: () => void;
  children: ReactNode;
};

/** The frame around every page of a signed-in user. */
export function Shell({ user, hash, menu, headerScreens, onSignOut, children }: Props) {
  const [userMenu, setUserMenu] = useState(false);
  // Not Carbon's HeaderContainer: it rebuilds everything inside on each change, which empties the page's fields.
  const [isSideNavExpanded, setSideNavExpanded] = useState(false);
  const onClickSideNavExpand = () => setSideNavExpanded((open) => !open);

  // Choosing a page closes the user menu.
  useEffect(() => setUserMenu(false), [hash]);

  // On a narrow screen the menu lies over the page that was just chosen.
  const chosen = () => isSideNavExpanded && onClickSideNavExpand();

  return (
    <>
      <Theme theme={appearance.headerColor ? themeOn(appearance.headerColor) : "g100"}>
        <Header aria-label={appearance.appName}>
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
            {appearance.logo && <img className="header-logo" src={imageUrl(appearance.logo)} alt="" />}
            {appearance.appName}
          </HeaderName>
          <HeaderGlobalBar>
            {headerScreens.map((name) => (
              <HeaderScreen key={name} name={name} />
            ))}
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
        className={appearance.sideMenuColor ? `cds--${themeOn(appearance.sideMenuColor)}` : undefined}
        expanded={isSideNavExpanded}
        onSideNavBlur={onClickSideNavExpand}
        onOverlayClick={onClickSideNavExpand}
        href="#main-content"
      >
        <SideNavItems>
          <SideNavLink
            renderIcon={HomeIcon}
            href="#"
            isActive={hash === pages.home.hash}
            onClick={chosen}
          >
            Home
          </SideNavLink>
          <SideMenu entries={menu} hash={hash} onChoose={chosen} />
        </SideNavItems>
      </SideNav>
      <Content id="main-content" tabIndex={-1}>{children}</Content>
    </>
  );
}
