import {
  Button,
  InlineNotification,
  Pagination,
  Select,
  SelectItem,
  SkeletonText,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  TextInput,
} from "@carbon/react";
import { useEffect, useState } from "react";
import { show } from "./format";
import { screenHash } from "./pages";
import { call, valueAt, type Params, type TablePage } from "./screenData";

/** A list: columns, filters sent to the API, paging in the browser, and a row that opens another screen. */
export function TableView({ page, params }: { page: TablePage; params: Params }) {
  const [rows, setRows] = useState<unknown[]>();
  const [problem, setProblem] = useState("");
  const [filters, setFilters] = useState<Record<string, string>>({});
  const [applied, setApplied] = useState<Record<string, string>>({});
  const [shown, setShown] = useState({ page: 1, size: page.pageSize ?? 20 });

  useEffect(() => {
    let current = true;
    setRows(undefined);
    setProblem("");
    call(page.source.api, params, undefined, applied).then(
      (answer) => {
        if (!current) return;
        const list = Array.isArray(answer) ? answer : (answer as { rows?: unknown[] } | undefined)?.rows;
        if (Array.isArray(list)) setRows(list);
        else setProblem("The list did not come back as a list of rows");
        setShown((was) => ({ ...was, page: 1 }));
      },
      (error: Error) => current && setProblem(error.message),
    );
    return () => {
      current = false;
    };
  }, [page, params, applied]);

  const open = (row: unknown) => {
    const action = page.rowAction;
    if (!action) return;
    const param = action.param ?? "id";
    const value = valueAt(row, param);
    if (value !== undefined && value !== null) location.hash = screenHash(action.open, { [param]: String(value) });
  };

  const visible = (rows ?? []).slice((shown.page - 1) * shown.size, shown.page * shown.size);

  return (
    <>
      <div className="screen-toolbar">
        {page.filters?.map((filter) =>
          filter.type === "select" ? (
            <Select
              key={filter.field}
              id={`filter-${filter.field}`}
              labelText={filter.title ?? filter.field}
              value={filters[filter.field] ?? ""}
              onChange={(e) => setFilters({ ...filters, [filter.field]: e.target.value })}
            >
              <SelectItem value="" text="All" />
              {filter.options?.map((option) => <SelectItem key={option} value={option} text={option} />)}
            </Select>
          ) : (
            <TextInput
              key={filter.field}
              id={`filter-${filter.field}`}
              labelText={filter.title ?? filter.field}
              value={filters[filter.field] ?? ""}
              onChange={(e) => setFilters({ ...filters, [filter.field]: e.target.value })}
            />
          ),
        )}
        {page.filters && page.filters.length > 0 && (
          <Button kind="tertiary" size="md" onClick={() => setApplied(filters)}>
            Apply
          </Button>
        )}
        {page.actions?.map((action) => (
          <Button key={action.label} size="md" onClick={() => (location.hash = screenHash(action.open))}>
            {action.label}
          </Button>
        ))}
      </div>
      {problem && <InlineNotification kind="error" lowContrast hideCloseButton title={problem} />}
      {!rows && !problem && <SkeletonText paragraph lineCount={4} />}
      {rows && (
        <>
          <Table size="lg">
            <TableHead>
              <TableRow>
                {page.columns.map((column) => (
                  <TableHeader key={column.field}>{column.title}</TableHeader>
                ))}
              </TableRow>
            </TableHead>
            <TableBody>
              {visible.map((row, index) => (
                <TableRow
                  key={index}
                  className={page.rowAction ? "clickable" : undefined}
                  onClick={() => open(row)}
                >
                  {page.columns.map((column) => (
                    <TableCell key={column.field}>{show(valueAt(row, column.field), column.format)}</TableCell>
                  ))}
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {rows.length === 0 && <p className="screen-empty">Nothing to show.</p>}
          {rows.length > shown.size && (
            <Pagination
              page={shown.page}
              pageSize={shown.size}
              pageSizes={[10, 20, 50, 100]}
              totalItems={rows.length}
              onChange={({ page: next, pageSize }) => setShown({ page: next, size: pageSize })}
            />
          )}
        </>
      )}
    </>
  );
}
