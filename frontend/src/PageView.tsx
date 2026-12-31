import { InlineNotification, Loading } from "@carbon/react";
import { useEffect, useState } from "react";
import { ApiError, screen, type ScreenBundle } from "./api";
import { DetailView } from "./DetailView";
import { FormView } from "./FormView";
import { TableView } from "./TableView";
import { ReactScreen, type ReactManifest } from "./ReactScreen";
import type { Page, Params } from "./screenData";

/** Renders a stored page or mounts a compiled React screen. */
export function PageView({ name, params, draft = false }: { name: string; params: Params; draft?: boolean }) {
  // What was read, and for which screen: while another screen is being read, the last one is not shown as this one.
  const [read, setRead] = useState<{
    name: string; draft: boolean; page?: Page | ReactManifest; bundle?: ScreenBundle; problem?: ApiError | Error;
  }>();

  useEffect(() => {
    let cancelled = false;
    setRead(undefined);
    screen(name, draft).then(
      (live) => {
        if (!cancelled) setRead({ name, draft, page: live.definition as Page | ReactManifest, bundle: live.bundle });
      },
      (error: Error) => {
        if (!cancelled) setRead({ name, draft, problem: error });
      },
    );
    return () => { cancelled = true; };
  }, [name, draft]);

  const current = read && read.name === name && read.draft === draft ? read : undefined;
  const page = current?.page;
  const problem = current?.problem;
  // data-screen says which screen is on show, once it has been read: the browser add-on's runner waits for it.
  const mark = { "data-screen": name, style: { display: "contents" } } as const;

  if (problem) {
    const gone = problem instanceof ApiError && (problem.status === 403 || problem.status === 404);
    return gone ? (
      <div {...mark}>
        <h1 className="page-title">Not available</h1>
        <p>This page does not exist, or your roles do not include it.</p>
      </div>
    ) : (
      <div {...mark}>
        <InlineNotification kind="error" lowContrast hideCloseButton title={problem.message} />
      </div>
    );
  }
  if (!page) return <Loading description="Loading" withOverlay={false} />;
  if (page.kind === "react") {
    return (
      <div {...mark}>
        {current?.bundle ? (
          <ReactScreen key={JSON.stringify(params)} name={name} page={page} bundle={current.bundle} params={params} />
        ) : (
          <InlineNotification kind="error" lowContrast hideCloseButton title="The React screen bundle is missing" />
        )}
      </div>
    );
  }

  return (
    <div {...mark}>
      <h1 className="page-title">{page.title}</h1>
      {page.kind === "table" ? (
        <TableView page={page} params={params} />
      ) : page.kind === "form" ? (
        <FormView page={page} params={params} />
      ) : (
        <DetailView page={page} params={params} />
      )}
    </div>
  );
}
