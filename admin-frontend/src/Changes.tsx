import { Button, Search, Select, SelectItem } from "@carbon/react";
import { API, type Change, useApi } from "./api";
import { ChangeList } from "./ChangeList";
import { ModuleSelect, useModules } from "./modules";
import { Message } from "./ui";

const PAGE = 25;

export function Changes({ params, refresh }: { params: URLSearchParams; refresh: number }) {
  const modules = useModules(refresh).data ?? [];
  const module = params.get("module") ?? "";
  const code = params.get("code") ?? "";
  const before = params.get("before") ?? "";
  const kind = params.get("kind") ?? "";

  const query = new URLSearchParams({ limit: String(PAGE) });
  if (module && module !== "SHARED") query.set("module", module);
  if (code) query.set("code", code);
  if (before) query.set("before", before);
  if (kind) query.set("kind", kind);
  const { data, error } = useApi<Change[]>(`${API}/changes?${query}`, refresh);

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#changes?${next}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };

  return (
    <>
      <div className="filters">
        <Select id="kind" size="sm" labelText="What changed" hideLabel value={kind}
          onChange={(e) => set({ kind: e.target.value, before: "" })}>
          <SelectItem value="" text="All changes" />
          <SelectItem value="requirements" text="Requirements" />
          <SelectItem value="services" text="Services" />
          <SelectItem value="menus" text="Menus" />
          <SelectItem value="guide" text="User guide" />
        </Select>
        <ModuleSelect modules={modules} value={module} onChange={(value) => set({ module: value, before: "" })} shared={false} />
        <Search size="sm" labelText="Item code" placeholder="Item code, such as FR-08" value={code}
          onChange={(e) => set({ code: e.target.value.trim().toUpperCase(), before: "" })} />
        {before && <Button kind="ghost" size="sm" onClick={() => set({ before: "" })}>Newest</Button>}
        {data?.length === PAGE && (
          <Button kind="tertiary" size="sm" onClick={() => set({ before: String(data[data.length - 1].change) })}>Older</Button>
        )}
      </div>
      <p className="muted">
        Every change to requirements, links, modules, releases, services, menu entries and guide pages, newest first. When
        filtered, a change lists only the matching entries. Who made it is not recorded.
      </p>
      {!data || data.length === 0 ? (
        // A code that is still being typed is simply not found yet.
        <Message error={code && error === "HTTP 404" ? undefined : error}
                 empty={data ? "No changes." : code && error ? "No such item." : undefined} />
      ) : (
        <div className="pane changes-pane">
          <ChangeList changes={data} href={(item) => `#requirements/${item}`} />
        </div>
      )}
    </>
  );
}
