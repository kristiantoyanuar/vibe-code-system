import { Tag } from "@carbon/react";
import type { ReactNode } from "react";
import type { Format } from "./screenData";

const asDate = (value: unknown) => {
  const date = new Date(String(value));
  return Number.isNaN(date.getTime()) ? undefined : date;
};

/** How a value is shown. Always as text, never as HTML, so the data cannot add anything to the page. */
export function show(value: unknown, format: Format = "text"): ReactNode {
  if (value === null || value === undefined || value === "") return "";
  switch (format) {
    case "number":
      return Number.isFinite(Number(value)) ? Number(value).toLocaleString() : String(value);
    case "money":
      return Number.isFinite(Number(value))
        ? Number(value).toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })
        : String(value);
    case "date":
      return asDate(value)?.toLocaleDateString() ?? String(value);
    case "datetime":
      return asDate(value)?.toLocaleString() ?? String(value);
    case "boolean":
      return value === true || value === "true" ? "Yes" : "No";
    case "tag":
      return <Tag type="gray">{String(value)}</Tag>;
    default:
      return typeof value === "object" ? JSON.stringify(value) : String(value);
  }
}
