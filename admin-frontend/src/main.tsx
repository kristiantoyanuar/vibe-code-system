import { Button, InlineNotification, Loading } from "@carbon/react";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Box } from "./Box";
import { Cases } from "./Cases";
import { Runs } from "./Runs";
import { Suites } from "./Suites";
import { McpAccess } from "./McpAccess";
import { Menus } from "./Menus";
import { Centered } from "./Centered";
import { Changes } from "./Changes";
import { Info } from "./Toolbar";
import { Documents } from "./Documents";
import { Email } from "./Email";
import { DataModel } from "./DataModel";
import { GitTab } from "./GitTab";
import { PasswordForm } from "./PasswordForm";
import { Overview } from "./Overview";
import { Permissions } from "./Permissions";
import { Quality } from "./Quality";
import { Releases } from "./Releases";
import { TechnicalReference } from "./Reference";
import { Workspace } from "./Workspace";
import { UserGuide } from "./UserGuide";
import { Specification } from "./Specification";
import { Screens } from "./Screens";
import { Requirements } from "./Requirements";
import { RequirementViews } from "./RequirementViews";
import { Services } from "./Services";
import { Shell, TABS, VIEWS, type Tab } from "./Shell";
import { SignIn } from "./SignIn";
import { Tracker } from "./Tracker";
import { Users } from "./Users";
import { me, SESSION_LOST, SIGN_IN_NOTICE, signOut, type Me } from "./api";
import "./style.scss";

/** The address after # is "tab" or "tab/selection", optionally followed by "?" and view settings. */
const route = () => {
  const [path, query = ""] = location.hash.slice(1).split("?");
  const [tab, selected] = path.split("/");
  return { tab, selected: selected || undefined, params: new URLSearchParams(query) };
};

function Tabs({ user, problem, onSignOut }: { user: Me; problem: string; onSignOut: () => void }) {
  const [{ tab, selected, params }, setRoute] = useState(route);
  const [refresh, setRefresh] = useState(0);

  useEffect(() => {
    const changed = () => setRoute(route());
    addEventListener("hashchange", changed);
    return () => removeEventListener("hashchange", changed);
  }, []);

  const current = tab in TABS ? (tab as Tab) : "overview";
  const viewed = VIEWS.some((v) => v.tab === current);
  const lead = viewed ? <RequirementViews current={current} selected={selected} params={params} /> : null;

  useEffect(() => {
    document.title = `${TABS[current].title} - Veridia HQ`;
  }, [current]);

  return (
    <Shell current={current} user={user} onRefresh={() => setRefresh((n) => n + 1)} onSignOut={onSignOut}>
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      <h1 className="page-title">
        {viewed ? "Requirements" : TABS[current].title}
        {current === "changes" && (
          <Info label="About this page">
            Every change to requirements, links, modules, releases, services, menu entries, guide pages and documents, newest first.
            When filtered, a change lists only the matching entries. Who made it is not recorded.
          </Info>
        )}
      </h1>
            {current === "overview" && <Overview params={params} refresh={refresh} />}
      {current === "requirements" && <Requirements selected={selected} params={params} refresh={refresh} lead={lead} />}
      {current === "tracker" && <Tracker selected={selected} params={params} refresh={refresh} lead={lead} />}
      {current === "quality" && <Quality selected={selected} params={params} refresh={refresh} />}
      {current === "permissions" && <Permissions selected={selected} params={params} refresh={refresh} />}
      {current === "specification" && <Specification params={params} refresh={refresh} />}
      {current === "documents" && <Workspace selected={selected} at={params.get("at")} refresh={refresh} />}
      {current === "guide" && <UserGuide selected={selected} params={params} refresh={refresh} />}
      {current === "reference" && <TechnicalReference refresh={refresh} />}
      {current === "cases" && <Cases selected={selected} params={params} refresh={refresh} />}
      {current === "suites" && <Suites selected={selected} refresh={refresh} />}
      {current === "runs" && <Runs selected={selected} refresh={refresh} />}
      {current === "releases" && <Releases selected={selected} refresh={refresh} />}
      {current === "users" && <Users refresh={refresh} />}
      {current === "datamodel" && <DataModel selected={selected} params={params} refresh={refresh} />}
      {current === "processes" && <Documents selected={selected} refresh={refresh} />}
      {current === "screens" && <Screens selected={selected} params={params} refresh={refresh} />}
      {current === "services" && <Services selected={selected} params={params} refresh={refresh} />}
      {current === "menus" && <Menus refresh={refresh} />}
      {current === "email" && <Email refresh={refresh} />}
      {current === "access" && <McpAccess refresh={refresh} />}
      {current === "changes" && <Changes params={params} refresh={refresh} />}
      {current === "box" && <Box refresh={refresh} />}
      {current === "git" && <GitTab selected={selected} params={params} refresh={refresh} />}
    </Shell>
  );
}

function App() {
  // undefined until the server has answered, null when nobody (who may use this app) is signed in.
  const [user, setUser] = useState<Me | null>();
  const [problem, setProblem] = useState("");
  // Said on the sign-in page, after a user without the role ADMIN was signed out.
  const [notice, setNotice] = useState("");

  const load = useCallback(
    () =>
      me()
        .then(async (found) => {
          setProblem("");
          if (found && !found.roles.includes("ADMIN")) {
            // Before anything else, also for a temporary password: this app is for ADMIN only.
            await signOut().catch(() => undefined);
            setNotice(`${found.displayName} does not have the role ADMIN, so the admin app is not open to this user. Signed out.`);
            setUser(null);
            return;
          }
          // Not the same object again, or every tab would be drawn anew each time the window gains focus.
          setUser((before) => (before && found && JSON.stringify(before) === JSON.stringify(found) ? before : found));
          if (found) setNotice("");
        })
        .catch((error: Error) => setProblem(error.message)),
    [],
  );

  // Asked again when the window gains focus or the API turns a request away, so that an ended session shows.
  useEffect(() => {
    load();
    addEventListener("focus", load);
    addEventListener(SESSION_LOST, load);
    // After an import every session is gone: the page that did it says so on the sign-in page.
    const said = (event: Event) => setNotice(String((event as CustomEvent).detail));
    addEventListener(SIGN_IN_NOTICE, said);
    return () => {
      removeEventListener(SIGN_IN_NOTICE, said);
      removeEventListener("focus", load);
      removeEventListener(SESSION_LOST, load);
    };
  }, [load]);

  async function leave() {
    try {
      await signOut();
      location.hash = "";
      setNotice("");
      setUser(null);
      setProblem("");
    } catch (error) {
      setProblem(`Not signed out: ${(error as Error).message}`);
    }
  }

  useEffect(() => {
    if (!user) document.title = "Sign in - Veridia HQ";
  }, [user]);

  const alert = problem && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />;

  if (user === undefined) {
    return problem ? (
      <Centered title="Not available">
        {alert}
        <Button onClick={load}>Try again</Button>
      </Centered>
    ) : (
      <Loading description="Loading" />
    );
  }

  if (user === null) return <SignIn onSignedIn={load} notice={notice} />;

  if (user.mustChangePassword) {
    return (
      <Centered title="Choose your password">
        <p className="centered__note">Your password is temporary. Replace it to continue.</p>
        {alert}
        <PasswordForm username={user.username} onChanged={load} />
        <Button kind="ghost" onClick={leave}>
          Sign out
        </Button>
      </Centered>
    );
  }

  return <Tabs user={user} problem={problem} onSignOut={leave} />;
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
