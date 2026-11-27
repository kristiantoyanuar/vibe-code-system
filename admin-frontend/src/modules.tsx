import { useApi } from "./api";

export type Module = { code: string; name: string; parent: string | null; requirements: number };

export const useModules = (refresh: number) => useApi<Module[]>("/api/modules", refresh);

type SelectProps = { modules: Module[]; value: string; onChange: (code: string) => void; shared?: boolean };

export function ModuleSelect({ modules, value, onChange, shared = true }: SelectProps) {
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)} aria-label="Module">
      <option value="">All modules</option>
      {modules.map((module) => (
        <option key={module.code} value={module.code}>
          {module.parent ? "   " : ""}{module.name}
        </option>
      ))}
      {shared && <option value="SHARED">Shared (no module)</option>}
    </select>
  );
}
