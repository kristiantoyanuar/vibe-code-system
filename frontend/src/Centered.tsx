import { Tile } from "@carbon/react";
import type { ReactNode } from "react";
import { appearance } from "./appearance";

/** A page without the shell: signing in, and replacing a temporary password. */
export function Centered({ title, children }: { title: string; children: ReactNode }) {
  return (
    <main className="centered">
      <Tile className="centered__box">
        <p className="centered__product">{appearance.appName}</p>
        <h1 className="centered__title">{title}</h1>
        {children}
      </Tile>
    </main>
  );
}
