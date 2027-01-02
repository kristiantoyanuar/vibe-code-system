import { Button, InlineNotification, Loading, ToastNotification } from "@carbon/react";
import { StrictMode, useCallback, useEffect, useMemo, useState } from "react";
import { createRoot } from "react-dom/client";
import { appearance, loadAppearance } from "./appearance";
import { me, menu, signOut, type Me, type MenuEntry } from "./api";
import { Centered } from "./Centered";
import { Home } from "./Home";
import { MenuPage } from "./MenuPage";
import { menuCodeAt, pageAt, pages, screenAt } from "./pages";
import { PageView } from "./PageView";
import { PasswordForm } from "./PasswordForm";
import { Shell } from "./Shell";
import { SignIn } from "./SignIn";
import "./style.scss";

function App() {
  // undefined until the server has answered, null when nobody is signed in.
  const [user, setUser] = useState<Me | null>();
  const [problem, setProblem] = useState("");
  const [changed, setChanged] = useState(false);
  const [hash, setHash] = useState(() => location.hash);
  // undefined until the server has answered.
  const [entries, setEntries] = useState<MenuEntry[]>();

  const load = useCallback(
    () =>
      me()
        .then(async (found) => {
          setUser(found);
          setEntries(found && !found.mustChangePassword ? await menu() : undefined);
          setProblem("");
        })
        .catch((error: Error) => setProblem(error.message)),
    [],
  );

  // Asked again when the page or the window changes, so that an ended session, changed roles or menu show.
  useEffect(() => {
    load();
    const moved = () => {
      setHash(location.hash);
      setChanged(false);
      load();
    };
    addEventListener("hashchange", moved);
    addEventListener("focus", load);
    return () => {
      removeEventListener("hashchange", moved);
      removeEventListener("focus", load);
    };
  }, [load]);

  const code = menuCodeAt(hash);
  const sideEntries = useMemo(() => entries?.filter((found) => found.place !== "header") ?? [], [entries]);
  // A test sign-in (screen_preview, screen_test) sees the screen under test alone, without the header's screens.
  const headerScreens = useMemo(
    () =>
      user?.username.startsWith("test.")
        ? []
        : [...new Set((entries ?? [])
            .filter((found) => found.place === "header")
            .sort((a, b) => a.position - b.position)
            .flatMap((found) => (found.screen ? [found.screen] : [])))],
    [entries, user],
  );
  const entry = sideEntries.find((found) => found.code === code);
  const opened = useMemo(() => screenAt(hash), [hash]);
  const page = pageAt(hash);
  const title = opened ? "Screen" : code === undefined ? page.title : (entry?.title ?? "Not available");

  useEffect(() => {
    document.title = `${user ? title : "Sign in"} - ${appearance.appName}`;
  }, [user, title]);

  async function confirmSession() {
    const found = await me();
    if (!found) throw new Error("Session unavailable");
    const allowed = found.mustChangePassword ? undefined : await menu();
    setProblem("");
    setEntries(allowed);
    setUser(found);
    requestAnimationFrame(() => {
      const heading = document.querySelector<HTMLElement>("h1");
      if (heading) {
        heading.tabIndex = -1;
        heading.focus();
      }
    });
  }

  async function leave() {
    try {
      await signOut();
      location.hash = "";
      setUser(null);
      setEntries(undefined);
      setProblem("");
    } catch (error) {
      setProblem(`Not signed out: ${(error as Error).message}`);
    }
  }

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

  if (user === null) return <SignIn onSignedIn={confirmSession} />;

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

  return (
    <Shell user={user} hash={code === undefined && !opened ? page.hash : hash} menu={sideEntries} headerScreens={headerScreens} onSignOut={leave}>
      {alert}
      {opened ? (
        <PageView key={hash} name={opened.name} params={opened.params} draft={opened.draft} />
      ) : code !== undefined ? (
        entries ? (
          <MenuPage entry={entry} />
        ) : (
          !problem && <Loading description="Loading" withOverlay={false} />
        )
      ) : page === pages.password ? (
        <>
          <h1 className="page-title">Change password</h1>
          {changed && (
            <ToastNotification
              kind="success"
              lowContrast
              title="Password changed"
              subtitle="Your other sessions are signed out."
              onClose={() => (setChanged(false), true)}
            />
          )}
          <div className="page-form">
            <PasswordForm username={user.username} onChanged={() => setChanged(true)} />
          </div>
        </>
      ) : (
        <Home user={user} />
      )}
    </Shell>
  );
}

loadAppearance().then(() =>
  createRoot(document.getElementById("root")!).render(
    <StrictMode>
      <App />
    </StrictMode>,
  ),
);
