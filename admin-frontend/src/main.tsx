import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Changes } from "./Changes";
import { Documents } from "./Documents";
import { DataModel } from "./DataModel";
import { GitTab } from "./GitTab";
import { Permissions } from "./Permissions";
import { Requirements } from "./Requirements";
import { Services } from "./Services";
import { Shell, TABS, type Tab } from "./Shell";
import { Users } from "./Users";
import "./style.scss";

/** The address after # is "tab" or "tab/selection", optionally followed by "?" and view settings. */
const route = () => {
  const [path, query = ""] = location.hash.slice(1).split("?");
  const [tab, selected] = path.split("/");
  return { tab, selected: selected || undefined, params: new URLSearchParams(query) };
};

function App() {
  const [{ tab, selected, params }, setRoute] = useState(route);
  const [refresh, setRefresh] = useState(0);

  useEffect(() => {
    const changed = () => setRoute(route());
    addEventListener("hashchange", changed);
    return () => removeEventListener("hashchange", changed);
  }, []);

  const current = tab in TABS ? (tab as Tab) : "requirements";

  useEffect(() => {
    document.title = `${TABS[current].title} - Veridia HQ`;
  }, [current]);

  return (
    <Shell current={current} onRefresh={() => setRefresh((n) => n + 1)}>
      <h1 className="page-title">{TABS[current].title}</h1>
      {current === "requirements" && <Requirements selected={selected} params={params} refresh={refresh} />}
      {current === "permissions" && <Permissions selected={selected} params={params} refresh={refresh} />}
      {current === "users" && <Users refresh={refresh} />}
      {current === "datamodel" && <DataModel selected={selected} params={params} refresh={refresh} />}
      {current === "processes" && <Documents selected={selected} refresh={refresh} />}
      {current === "services" && <Services selected={selected} params={params} refresh={refresh} />}
      {current === "changes" && <Changes params={params} refresh={refresh} />}
      {current === "git" && <GitTab selected={selected} params={params} refresh={refresh} />}
    </Shell>
  );
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
