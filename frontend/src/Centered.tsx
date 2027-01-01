import { Tile } from "@carbon/react";
import type { ReactNode } from "react";
import { appearance, imageUrl, themeOn } from "./appearance";

type Props = {
  title: string;
  /** The sign-in page has its own look. */
  signIn?: boolean;
  children: ReactNode;
};

/** A page without the shell: signing in, and replacing a temporary password. */
export function Centered({ title, signIn = false, children }: Props) {
  const { appName, signInColor: colour, signInText: text, signInNotice: notice } = appearance;
  const { logo, signInImage: picture } = appearance;
  const split = signIn && appearance.signInLayout === "split";
  const painted = signIn
    ? {
        backgroundColor: colour || undefined,
        backgroundImage: picture ? `url(${imageUrl(picture)})` : undefined,
      }
    : undefined;
  // The name beside it already says what it is.
  const mark = logo && <img className="centered__logo" src={imageUrl(logo)} alt="" />;
  const welcome = signIn && text && <p className="centered__text">{text}</p>;

  const box = (
    <Tile className="centered__box">
      {!split && mark}
      {!split && <p className="centered__product">{appName}</p>}
      <h1 className="centered__title">{title}</h1>
      {!split && welcome}
      {children}
      {signIn && notice && <p className="centered__notice">{notice}</p>}
    </Tile>
  );

  if (!split) {
    return (
      <main className="centered centered--painted" style={painted}>
        {box}
      </main>
    );
  }

  return (
    <main className="split">
      {/* Over a picture the text is light, on a shade that the style sheet lays over it. */}
      <div
        className={`split__panel cds--${colour && !picture ? themeOn(colour) : "g100"}`}
        style={
          picture
            ? { ...painted, backgroundImage: `linear-gradient(rgb(0 0 0 / 55%), rgb(0 0 0 / 55%)), url(${imageUrl(picture)})` }
            : painted
        }
      >
        {mark}
        <p className="split__name">{appName}</p>
        {welcome}
      </div>
      <div className="centered">{box}</div>
    </main>
  );
}
