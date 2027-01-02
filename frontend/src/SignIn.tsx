import { ArrowRight } from "@carbon/icons-react";
import { Button, Form, InlineNotification, PasswordInput, Stack, TextInput } from "@carbon/react";
import { type FormEvent, useState } from "react";
import { ApiError, signIn } from "./api";
import { appearance } from "./appearance";
import { Centered } from "./Centered";

export function SignIn({ onSignedIn }: { onSignedIn: () => Promise<void> }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (busy || !username.trim() || !password) return;
    setBusy(true);
    let accepted = false;
    setError("");
    try {
      await signIn(username.trim(), password);
      accepted = true;
      await onSignedIn();
    } catch (e) {
      const refused = !accepted && e instanceof ApiError && [401, 403].includes(e.status);
      setError(refused
        ? "Sign-in was refused. Check your details and try again."
        : "We could not confirm your session. Refresh the page to check before trying again.");
      requestAnimationFrame(() => document.getElementById("password")?.focus());
      setPassword("");
      setBusy(false);
    }
  }

  return (
    <Centered title={appearance.signInHeading} signIn>
      <Form onSubmit={submit}>
        <Stack gap={6}>
          {error && <InlineNotification kind="error" lowContrast hideCloseButton title={error} />}
          <TextInput
            id="username"
            labelText="User name"
            autoComplete="username"
            autoFocus
            required
            value={username}
            onChange={(e) => setUsername(e.target.value)}
          />
          <PasswordInput
            id="password"
            labelText="Password"
            autoComplete="current-password"
            required
            value={password}
            onChange={(e) => setPassword(e.target.value)}
          />
          <Button type="submit" renderIcon={ArrowRight} disabled={busy || !username.trim() || !password}>
            {busy ? "Signing in..." : "Sign in"}
          </Button>
        </Stack>
      </Form>
    </Centered>
  );
}
