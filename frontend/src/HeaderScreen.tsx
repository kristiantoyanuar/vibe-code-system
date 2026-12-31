import { useEffect, useState } from "react";
import { screen, type ScreenBundle } from "./api";
import { ReactScreen, type ReactManifest } from "./ReactScreen";
import type { Page, Params } from "./screenData";

// Keeps the reference stable, so that the screen is not mounted again.
const NO_PARAMS: Params = {};

/** The screen of a header entry. One that cannot be read or is not a React screen leaves its place empty. */
export function HeaderScreen({ name }: { name: string }) {
  const [read, setRead] = useState<{ page: ReactManifest; bundle: ScreenBundle }>();

  useEffect(() => {
    let cancelled = false;
    screen(name).then(
      (live) => {
        const page = live.definition as Page | ReactManifest;
        if (!cancelled && page.kind === "react" && live.bundle) setRead({ page, bundle: live.bundle });
      },
      (error: Error) => console.error(`Header screen ${name}:`, error.message),
    );
    return () => {
      cancelled = true;
    };
  }, [name]);

  return read ? <ReactScreen name={name} {...read} params={NO_PARAMS} inHeader /> : null;
}
