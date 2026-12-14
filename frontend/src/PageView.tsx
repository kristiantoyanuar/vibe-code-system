import { InlineNotification, Loading } from "@carbon/react";
import { useEffect, useState } from "react";
import { ApiError, screen } from "./api";
import { DetailView } from "./DetailView";
import { FormView } from "./FormView";
import { TableView } from "./TableView";
import type { Page, Params } from "./screenData";

/** Shows a screen: the page the server holds for the name, built only from the three kinds of page. */
export function PageView({ name, params, draft = false }: { name: string; params: Params; draft?: boolean }) {
  // What was read, and for which screen: while another screen is being read, the last one is not shown as this one.
  const [read, setRead] = useState<{ name: string; draft: boolean; page?: Page; problem?: ApiError | Error }>();

  useEffect(() => {
    setRead(undefined);
    screen(name, draft).then(
      (live) => setRead({ name, draft, page: live.definition as Page }),
      (error: Error) => setRead({ name, draft, problem: error }),
    );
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
