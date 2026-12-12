import { Select, SelectItem } from "@carbon/react";
import { useId } from "react";
import { API, useApi } from "./api";

export type Module = { code: string; name: string; parent: string | null; requirements: number };

export const useModules = (refresh: number) => useApi<Module[]>(`${API}/modules`, refresh);

type SelectProps = { modules: Module[]; value: string; onChange: (code: string) => void; shared?: boolean };

export function ModuleSelect({ modules, value, onChange, shared = true }: SelectProps) {
  return (
    <Select id={useId()} className="select--module" size="sm" labelText="Module" hideLabel value={value} onChange={(e) => onChange(e.target.value)}>
      <SelectItem value="" text="Modules" />
      {modules.map((module) => (
        <SelectItem key={module.code} value={module.code} text={`${module.parent ? "   " : ""}${module.name}`} />
      ))}
      {shared && <SelectItem value="SHARED" text="Shared (no module)" />}
    </Select>
  );
}
