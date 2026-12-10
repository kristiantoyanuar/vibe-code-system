import { Button, Form, InlineNotification, PasswordInput, Stack } from "@carbon/react";
import { type FormEvent, useState } from "react";
import { changePassword } from "./api";

// The same limit as the server's.
const MIN = 10;
const MAX = 200;

export function PasswordForm({ username, onChanged }: { username: string; onChanged: () => void | Promise<void> }) {
  const [current, setCurrent] = useState("");
  const [next, setNext] = useState("");
  const [again, setAgain] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [tried, setTried] = useState(false);

  const tooShort = next.length < MIN;
  const differs = next !== again;

  async function submit(event: FormEvent) {
    event.preventDefault();
    setTried(true);
    setError("");
    if (tooShort || differs) return;
    setBusy(true);
    try {
      await changePassword(current, next);
      setCurrent("");
      setNext("");
      setAgain("");
      setTried(false);
      await onChanged();
    } catch (e) {
      // The server names the field it was sent.
      setError((e as Error).message.replace(/^currentPassword/, "The current password"));
    }
    setBusy(false);
  }

  return (
    <Form onSubmit={submit}>
      <Stack gap={6}>
        {error && <InlineNotification kind="error" lowContrast hideCloseButton title={error} />}
        {/* For password managers, which need to know whose password changes. */}
        <input type="text" autoComplete="username" value={username} readOnly hidden />
        <PasswordInput
          id="current-password"
          labelText="Current password"
          autoComplete="current-password"
          required
          value={current}
          onChange={(e) => setCurrent(e.target.value)}
        />
        <PasswordInput
          id="new-password"
          labelText="New password"
          helperText={`${MIN} to ${MAX} characters`}
          autoComplete="new-password"
          required
          maxLength={MAX}
          invalid={tried && tooShort}
          invalidText={`At least ${MIN} characters`}
          value={next}
          onChange={(e) => setNext(e.target.value)}
        />
        <PasswordInput
          id="repeat-password"
          labelText="New password again"
          autoComplete="new-password"
          required
          maxLength={MAX}
          invalid={tried && differs}
          invalidText="The two new passwords differ"
          value={again}
          onChange={(e) => setAgain(e.target.value)}
        />
        <Button type="submit" disabled={busy}>
          Change password
        </Button>
      </Stack>
    </Form>
  );
}
