import { send } from "./api";

// What a screen's page looks like. The server has checked it (docs/screens-design.md): these types only describe it.
export type Format = "text" | "number" | "date" | "datetime" | "money" | "tag" | "boolean";
export type Shown = { field: string; title: string; format?: Format };
export type Source = { api: string };
export type Button = { label: string; api?: string; confirm?: string; open?: string; style?: "primary" | "secondary" | "danger" };

export type TablePage = {
  kind: "table";
  title: string;
  source: Source;
  columns: Shown[];
  filters?: { field: string; title?: string; type: "select" | "text"; options?: string[] }[];
  rowAction?: { open: string; param?: string };
  actions?: { label: string; open: string }[];
  pageSize?: number;
};

export type Input = {
  name: string;
  label: string;
  type: "text" | "textarea" | "number" | "date" | "select" | "checkbox";
  required?: boolean;
  options?: string[];
  help?: string;
  max?: number;
};

export type FormPage = {
  kind: "form";
  title: string;
  load?: Source;
  fields: Input[];
  submit: { api: string; label?: string; open?: string };
};

export type DetailPage = { kind: "detail"; title: string; source: Source; fields: Shown[]; actions?: Button[] };

export type Page = TablePage | FormPage | DetailPage;

export type Params = Record<string, string>;

/** Calls an address written "METHOD /api/s/...", filling {name} from the screen's values. */
export function call(address: string, params: Params, body?: object, query?: Record<string, string>): Promise<unknown> {
  const [method, path] = address.split(" ");
  const filled = path.replace(/\{([a-z][A-Za-z0-9]*)\}/g, (_, name: string) => {
    if (params[name] === undefined) throw new Error(`This screen needs "${name}" and was opened without it`);
    return encodeURIComponent(params[name]);
  });
  const search = new URLSearchParams(Object.entries(query ?? {}).filter(([, value]) => value !== "")).toString();
  return send(method, search ? `${filled}?${search}` : filled, body);
}

/** A value of a record by a dotted path such as "customer.name". */
export function valueAt(record: unknown, field: string): unknown {
  return field.split(".").reduce<unknown>((value, key) => (value && typeof value === "object" ? (value as Record<string, unknown>)[key] : undefined), record);
}
