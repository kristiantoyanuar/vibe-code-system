import { InlineNotification, Loading } from "@carbon/react";
import { useEffect, useState } from "react";
import { ApiError, screen } from "./api";
import { DetailView } from "./DetailView";
import { FormView } from "./FormView";
import { TableView } from "./TableView";
import type { Page, Params } from "./screenData";

/** Shows a screen: the page the server holds for the name, built only from the three kinds of page. */
export function PageView({ name, params, draft = false }: { name: string; params: Params; draft?: boolean }) {
  const [page, setPage] = useState<Page>();
  const [problem, setProblem] = useState<ApiError | Error>();

  useEffect(() => {
    setPage(undefined);
    setProblem(undefined);
    screen(name, draft).then(
      (live) => setPage(live.definition as Page),
      (error: Error) => setProblem(error),
    );
  }, [name, draft]);

  if (problem) {
    const gone = problem instanceof ApiError && (problem.status === 403 || problem.status === 404);
    return gone ? (
      <>
        <h1 className="page-title">Not available</h1>
        <p>This page does not exist, or your roles do not include it.</p>
      </>
    ) : (
      <InlineNotification kind="error" lowContrast hideCloseButton title={problem.message} />
    );
  }
  if (!page) return <Loading description="Loading" withOverlay={false} />;

  return (
    <>
      <h1 className="page-title">{page.title}</h1>
      {page.kind === "table" ? (
        <TableView page={page} params={params} />
      ) : page.kind === "form" ? (
        <FormView page={page} params={params} />
      ) : (
        <DetailView page={page} params={params} />
      )}
    </>
  );
}
