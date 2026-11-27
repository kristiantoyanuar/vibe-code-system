import { Button, InlineNotification, Loading, ToastNotification } from "@carbon/react";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { me, signOut, type Me } from "./api";
import { Centered } from "./Centered";
import { Home } from "./Home";
import { pageAt, pages } from "./pages";
import { PasswordForm } from "./PasswordForm";
import { Shell } from "./Shell";
import { SignIn } from "./SignIn";
import "./style.scss";

function App() {
  // undefined until the server has answered, null when nobody is signed in.
  const [user, setUser] = useState<Me | null>();
  const [problem, setProblem] = useState("");
  const [changed, setChanged] = useState(false);
  const [page, setPage] = useState(() => pageAt(location.hash));

  const load = useCallback(
    () =>
      me().then(
        (found) => {
          setUser(found);
          setProblem("");
        },
        (error: Error) => setProblem(error.message),
      ),
    [],
  );

  // Asked again when the page or the window changes, so that an ended session or changed roles show.
  useEffect(() => {
    load();
    const moved = () => {
      setPage(pageAt(location.hash));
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

  useEffect(() => {
    document.title = `${user ? page.title : "Sign in"} - Super Engineer`;
  }, [user, page]);

  async function leave() {
    try {
      await signOut();
      location.hash = "";
      setUser(null);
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

  if (user === null) return <SignIn onSignedIn={load} />;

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
    <Shell user={user} page={page} onSignOut={leave}>
      {alert}
      {page === pages.password ? (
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

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
