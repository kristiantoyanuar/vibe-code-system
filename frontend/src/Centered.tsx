import { Tile } from "@carbon/react";
import type { ReactNode } from "react";
import { appearance, themeOn } from "./appearance";

type Props = {
  title: string;
  /** The sign-in page has its own look. */
  signIn?: boolean;
  children: ReactNode;
};

/** A page without the shell: signing in, and replacing a temporary password. */
export function Centered({ title, signIn = false, children }: Props) {
  const { appName, signInColor: colour, signInText: text, signInNotice: notice } = appearance;
  const split = signIn && appearance.signInLayout === "split";
  const painted = signIn && colour ? { background: colour } : undefined;
  const welcome = signIn && text && <p className="centered__text">{text}</p>;

  const box = (
    <Tile className="centered__box">
      {!split && <p className="centered__product">{appName}</p>}
      <h1 className="centered__title">{title}</h1>
      {!split && welcome}
      {children}
      {signIn && notice && <p className="centered__notice">{notice}</p>}
    </Tile>
  );

  if (!split) {
    return (
      <main className="centered" style={painted}>
        {box}
      </main>
    );
  }

  return (
    <main className="split">
      <div className={`split__panel cds--${colour ? themeOn(colour) : "g100"}`} style={painted}>
        <p className="split__name">{appName}</p>
        {welcome}
      </div>
      <div className="centered">{box}</div>
    </main>
  );
}
