import { Button, InlineLoading, InlineNotification, Search, Select, SelectItem, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tag, Checkbox, TextInput } from "@carbon/react";
import { useState } from "react";
import { API, ApiError, screenPreview, type Health, useApi } from "./api";
import { LABELS, ORDER, resultStatus, type Coverage, type Status } from "./coverage";
import { closeDetail, Drawer } from "./Drawer";
import { DiffLines } from "./FileDiff";
import { Implements } from "./Implementations";
import { History, Mark, Steps, TAGS } from "./Quality";
import {
  apisOf, draftChanges, filterScreens, gateOf, KINDS, pretty, previewParameters, qualityLink, testState,
  type PageDefinition, type ScreenDetail, type ScreenPreview, type ScreenRow, type TestState,
} from "./screenRules";
import { Chip, Info, Menu, Toolbar } from "./Toolbar";
import { Message, when } from "./ui";

type Props = { selected?: string; params: URLSearchParams; refresh: number };

const FILTERS = ["text", "kind", "status", "draft"];

/** The test status of a screen as a tag; "no scenarios" or "not deployed" as plain words. */
function TestTag({ state }: { state: TestState }) {
  if (!state.status) return <span className="muted">{state.note}</span>;
  return <Tag as="span" size="sm" type={TAGS[state.status]}>{LABELS[state.status]}</Tag>;
}

const codes = (list: string[], limit: number, href: (code: string) => string) =>
  list.length ? (
    <>
      {list.slice(0, limit).map((code, i) => <span key={code}>{i > 0 && ", "}<a href={href(code)} onClick={(e) => e.stopPropagation()}>{code}</a></span>)}
      {list.length > limit && <span className="muted"> +{list.length - limit}</span>}
    </>
  ) : <span className="muted">none</span>;

/** The screens: what each is, what it implements and calls, where it opens, and how its tests stand. Read only. */
export function Screens({ selected, params, refresh }: Props) {
  const { data, error } = useApi<ScreenRow[]>(`${API}/screens`, refresh);
  const coverage = useApi<Coverage>(`${API}/test-coverage`, refresh);

  const set = (changes: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(changes).forEach(([key, value]) => (value ? next.set(key, value) : next.delete(key)));
    history.replaceState(null, "", `#screens/${selected ?? ""}${next.size ? `?${next}` : ""}`);
    dispatchEvent(new HashChangeEvent("hashchange"));
  };
  // The filters stay in the address when another screen is chosen; the version shown does not.
  const kept = new URLSearchParams([...params].filter(([key]) => FILTERS.includes(key)));
  const href = (name: string, extra?: [string, string]) => {
    const query = new URLSearchParams(kept);
    if (extra) query.set(...extra);
    return `#screens/${name}${query.size ? `?${query}` : ""}`;
  };

  if (!data || !coverage.data) return <Message error={error ?? coverage.error} />;
  const state = (row: ScreenRow) => testState(row, coverage.data!);
  const filters = { text: params.get("text") ?? "", kind: params.get("kind") ?? "", status: params.get("status") ?? "", draft: params.get("draft") ?? "" };
  const shown = filterScreens(data, filters, state);
  const chosen = data.find((s) => s.name === selected);
  const filtering = FILTERS.some((key) => params.get(key));

  return (
    <>
      <Toolbar>
        <Search size="sm" labelText="Search" placeholder="Search" value={filters.text} onChange={(e) => set({ text: e.target.value })} />
        <Select id="screens-kind" size="sm" labelText="Kind" hideLabel value={filters.kind} onChange={(e) => set({ kind: e.target.value })}>
          <SelectItem value="" text="All kinds" />
          {KINDS.map((kind) => <SelectItem key={kind} value={kind} text={kind} />)}
        </Select>
        <Select id="screens-status" size="sm" labelText="Tests" hideLabel value={filters.status} onChange={(e) => set({ status: e.target.value })}>
          <SelectItem value="" text="All tests" />
          {ORDER.filter((s) => ["passed", "failed", "stale", "notrun"].includes(s)).map((s) => <SelectItem key={s} value={s} text={LABELS[s]} />)}
          <SelectItem value="none" text="No scenarios or not live" />
        </Select>
        <Menu label="More filters" kind="filters" count={filters.draft ? 1 : 0}>
          <Checkbox id="screens-draft" labelText="Draft differs from what runs" checked={filters.draft === "1"}
            onChange={(_, { checked }) => set({ draft: checked ? "1" : "" })} />
        </Menu>
        {filters.draft && <Chip text="Draft differs" onClear={() => set({ draft: "" })} />}
        <span className="grow">
          <Info label="How screens are shown">
            Test status uses the Quality tab's rule for scenarios stored in the running version. Only a pass on the
            version now running is a pass. APIs are those of the draft; requirements are those of the running version.
            <br />✓ passed · ✗ failed · ▒ stale · · not run.
          </Info>
        </span>
      </Toolbar>
      <div className="split documents single">
        <div className="pane">
          {!data.length ? (
            <Message empty="No screens yet. They appear here once screen_save has been used." />
          ) : !shown.length ? (
            <Message empty={filtering ? "Nothing matches." : "No screens."} />
          ) : (
            <Table size="sm" className="screens">
              <TableHead>
                <TableRow>
                  <TableHeader>Screen</TableHeader>
                  <TableHeader>Kind</TableHeader>
                  <TableHeader>Live</TableHeader>
                  <TableHeader>Requirements</TableHeader>
                  <TableHeader>APIs</TableHeader>
                  <TableHeader>Menu</TableHeader>
                  <TableHeader>Last test</TableHeader>
                </TableRow>
              </TableHead>
              <TableBody>
                {shown.map((row) => {
                  const st = state(row);
                  return (
                    <TableRow key={row.name} className="clickable" isSelected={row.name === selected} onClick={() => (location.hash = href(row.name))}>
                      <TableCell>
                        <a href={href(row.name)} onClick={(e) => e.stopPropagation()}>{row.name}</a>
                        <div className="muted">{row.title}</div>
                      </TableCell>
                      <TableCell>{row.kind}</TableCell>
                      <TableCell>
                        {row.liveVersion ? `v${row.liveVersion}` : <span className="muted">not running</span>}
                        {row.draftDiffers && <div><Tag as="span" size="sm" type="warm-gray">draft differs</Tag></div>}
                      </TableCell>
                      <TableCell>{codes(row.requirements, 3, (c) => `#requirements/${c}`)}</TableCell>
                      <TableCell className="text">
                        {row.apis.length ? row.apis.map((api) => <div key={api}><code>{api}</code></div>) : <span className="muted">none</span>}
                      </TableCell>
                      <TableCell>{row.menuEntries.length ? row.menuEntries.join(", ") : <span className="muted">none</span>}</TableCell>
                      <TableCell>
                        <TestTag state={st} />
                        {st.lastRunAt && <div className="muted">{when(st.lastRunAt)}</div>}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}
        </div>
        <Drawer open={!!chosen} onClose={() => closeDetail(["show"])} label="Screen">
          {chosen && <Detail key={chosen.name} row={chosen} state={state(chosen)} show={params.get("show")} href={href} refresh={refresh} />}
        </Drawer>
      </div>
    </>
  );
}

type DetailProps = { row: ScreenRow; state: TestState; show: string | null; href: (name: string, extra?: [string, string]) => string; refresh: number };

/** One screen: versions, the page as it runs, what the draft changes, its scenarios and a picture on request. */
function Detail({ row, state, show, href, refresh }: DetailProps) {
  const { name, liveVersion } = row;
  const path = `${API}/screens/${encodeURIComponent(name)}`;
  const draft = useApi<ScreenDetail>(path, refresh);
  const live = useApi<ScreenDetail>(liveVersion ? `${path}?version=${liveVersion}` : null, refresh);
  // Without a choice: what runs, or the draft if nothing does.
  const shown = show ?? (liveVersion ? String(liveVersion) : "draft");
  const other = shown !== "draft" && Number(shown) !== liveVersion ? shown : null;
  const asked = useApi<ScreenDetail>(other ? `${path}?version=${Number(other)}` : null, refresh);

  if (!draft.data || (liveVersion && !live.data)) return <Message error={draft.error ?? live.error} />;
  const page = shown === "draft" ? draft.data : other ? asked.data : live.data;
  const base = liveVersion ? live.data : undefined;
  const changes = base && row.draftDiffers ? draftChanges(base, draft.data) : [];
  const versions = draft.data.versions;
  const link = (value: string) => href(name, ["show", value]);
  const scenarios = (liveVersion ? base : draft.data)?.scenarios ?? {};
  const stored = Object.keys(scenarios).sort();

  return (
    <>
      <h2>
        {name} <span className="muted">{liveVersion ? `version ${liveVersion} is running` : "not running"}</span>
      </h2>
      <p>
        {row.title} <Tag as="span" size="sm" type="outline">{row.kind}</Tag>{" "}
        {liveVersion !== null && <TestTag state={state} />}
        {row.draftDiffers && <> <Tag as="span" size="sm" type="warm-gray">draft differs</Tag></>}
      </p>
      <p className="muted">
        Menu entries: {row.menuEntries.length ? row.menuEntries.join(", ") : "none"}.
      </p>
      {liveVersion && <Implements kind="screen" name={name} version={liveVersion} refresh={refresh} />}

      <h3>Picture</h3>
      <Preview key={liveVersion ?? "draft"} name={name} live={base?.definition} draft={draft.data.definition} />

      <h3>Versions ({versions.length})</h3>
      {versions.length ? (
        <Table size="sm">
          <TableHead>
            <TableRow>
              <TableHeader>Version</TableHeader><TableHeader>Deployed</TableHeader><TableHeader>Why</TableHeader>
              <TableHeader>Requirements</TableHeader><TableHeader>Test gate</TableHeader>
            </TableRow>
          </TableHead>
          <TableBody>
            {[...versions].reverse().map((v) => {
              const gate = gateOf(v);
              return (
                <TableRow key={v.version}>
                  <TableCell><a href={link(String(v.version))}>v{v.version}</a>{v.version === liveVersion && <div className="muted">running</div>}</TableCell>
                  <TableCell>{when(v.created_at)}</TableCell>
                  <TableCell className="text">{v.note}</TableCell>
                  <TableCell>{codes(v.requirements, 6, (c) => `#requirements/${c}`)}</TableCell>
                  <TableCell className={`text gate ${gate.kind}`}>
                    <Tag as="span" size="sm" type={gate.kind === "passed" ? "green" : gate.kind === "skipped" ? "warm-gray" : "gray"}>
                      {gate.kind === "passed" ? "passed" : gate.kind === "skipped" ? "skipped" : "none"}
                    </Tag>
                    <div className="muted">{gate.kind === "passed" ? gate.text.replace("passed ", "") : gate.kind === "skipped" ? gate.text.replace("skipped: ", "") : gate.text}</div>
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      ) : (
        <p className="muted">Never deployed.</p>
      )}

      <h3>Page definition</h3>
      <div className="filters">
        <Select id="screen-version" size="sm" inline labelText="Show" value={shown} onChange={(e) => (location.hash = link(e.target.value))}>
          <SelectItem value="draft" text={`Draft${row.draftDiffers ? " (not deployed)" : ""}`} />
          {[...versions].reverse().map((v) => (
            <SelectItem key={v.version} value={String(v.version)} text={`v${v.version}${v.version === liveVersion ? " (running)" : ""} · ${when(v.created_at)}`} />
          ))}
        </Select>
      </div>
      {page ? (
        <>
          <p className="muted">APIs it calls: {apisOf(page.definition).length ? apisOf(page.definition).map((api, i) => <span key={api}>{i > 0 && ", "}<code>{api}</code></span>) : "none"}</p>
          <pre className="page-json">{pretty(page.definition)}</pre>
        </>
      ) : (
        <Message error={asked.error} />
      )}

      {changes.length > 0 && (
        <>
          <h3>The draft against version {liveVersion}</h3>
          {changes.map((change) => (
            <div key={change.title}>
              <p className="muted">{change.title}{change.before === null ? " (new)" : change.after === null ? " (removed in the draft)" : ""}</p>
              <DiffLines before={change.before} after={change.after} />
            </div>
          ))}
        </>
      )}

      <h3>Scenarios ({stored.length}){liveVersion ? <span className="muted"> of version {liveVersion}</span> : <span className="muted"> of the draft</span>}</h3>
      {stored.length ? stored.map((test) => (
        <Scenario key={test} name={test} text={scenarios[test]} suite={state.suites.find((s) => s.test === test)} />
      )) : <p className="muted">No stored scenarios. The test gate has nothing to run.</p>}
    </>
  );
}

/** One stored scenario with its last run: the result of each step, and a link to its row in the Quality tab. */
function Scenario({ name, text, suite }: { name: string; text: Record<string, unknown>; suite?: import("./coverage").Suite }) {
  const status: Status | null = suite ? resultStatus(suite) : null;
  const proves = Array.isArray(text.proves) ? (text.proves as string[]) : [];
  return (
    <details className="scenario" open={status === "failed"}>
      <summary>
        {status && <Mark status={status} />} <b>{name}</b> as {String(text.role ?? "?")}{" "}
        {status && <Tag as="span" size="sm" type={TAGS[status]}>{LABELS[status]}</Tag>}
      </summary>
      <p className="muted">
        Proves {proves.length ? proves.map((code, i) => <span key={code}>{i > 0 && ", "}<a href={`#requirements/${code}`}>{code}</a></span>) : "no requirement"}.
        {suite && suite.run_id !== null && <> Last run #{suite.run_id}{suite.run_at && `, ${when(suite.run_at)}`}{suite.on_live_version ? " on what runs now" : ", not on what runs now"}.</>}
      </p>
      {suite?.message && <p className="message">{suite.message}</p>}
      {suite && suite.run_id !== null ? (
        <>
          <Steps suite={suite} />
          <History suite={suite} />
        </>
      ) : (
        <p className="muted">Never run. It runs with screen_test and as the gate of a deploy.</p>
      )}
      {suite && <p><a href={qualityLink(suite)}>Open this scenario in the Quality tab</a></p>}
      {!suite && <p><a href="#quality?view=suite">Open the Quality tab</a></p>}
    </details>
  );
}

/**
 * A picture of the screen for a role the admin chooses. Nothing is asked until the button is pressed, and the picture
 * is kept in this component only. Without the browser add-on the health check says "off", and the plain words
 * of the server are shown with no error styling.
 */
function Preview({ name, live, draft }: { name: string; live?: PageDefinition; draft: PageDefinition }) {
  const health = useApi<Health>(`${API}/health`, 0);
  const roles = useApi<{ code: string; title: string }[]>(`${API}/roles`, 0);
  const [role, setRole] = useState("ADMIN");
  const [version, setVersion] = useState<"live" | "draft">(live ? "live" : "draft");
  const [values, setValues] = useState<Record<string, string>>({});
  const [state, setState] = useState<{ busy: boolean; picture?: ScreenPreview; off?: string; error?: string }>({ busy: false });

  const names = (roles.data ?? []).filter((r) => r.code !== "ADMIN").sort((a, b) => a.title.localeCompare(b.title));
  const parameters = previewParameters(version === "live" ? live ?? draft : draft);
  const off = state.off ?? (health.data?.browser === "off" ? "No browser is installed here, so there is no picture. The add-on is optional." : undefined);

  async function take() {
    setState({ busy: true });
    try {
      const params = Object.fromEntries(parameters.map((parameter) => [parameter, values[parameter]]));
      setState({ busy: false, picture: await screenPreview(name, version, role, params) });
    } catch (e) {
      const error = e as ApiError;
      // The server says it in plain words when the add-on is not installed (409).
      if (error.status === 409) setState({ busy: false, off: error.message });
      else setState({ busy: false, error: error.message });
    }
  }

  return (
    <div className="preview">
      {off ? (
        <p className="muted">{off.charAt(0).toUpperCase() + off.slice(1)}{off.endsWith(".") ? "" : "."}</p>
      ) : (
        <>
          <div className="filters">
            <Select id="preview-role" size="sm" inline labelText="As" value={role} disabled={state.busy} onChange={(e) => setRole(e.target.value)}>
              <SelectItem value="ADMIN" text="ADMIN" />
              {names.map((r) => <SelectItem key={r.code} value={r.code} text={`${r.code} ${r.title}`} />)}
            </Select>
            <Select id="preview-version" size="sm" inline labelText="Of" value={version} disabled={state.busy} onChange={(e) => setVersion(e.target.value as "live" | "draft")}>
              {live && <SelectItem value="live" text="Running version" />}
              <SelectItem value="draft" text="Draft" />
            </Select>
            {parameters.map((parameter) => (
              <TextInput key={parameter} id={`preview-param-${parameter}`} labelText={parameter} size="sm"
                value={values[parameter] ?? ""} disabled={state.busy}
                onChange={(e) => setValues({ ...values, [parameter]: e.target.value })} />
            ))}
            <Button size="sm" kind="tertiary" onClick={take} disabled={state.busy || parameters.some((parameter) => !values[parameter]?.trim())}>
              {state.picture ? "Take it again" : "Show a picture"}
            </Button>
            {state.busy && <InlineLoading description="Taking the picture..." />}
          </div>
          {state.error && <InlineNotification kind="error" lowContrast hideCloseButton title="No picture:" subtitle={state.error} />}
          {state.picture && (
            <>
              <img className="preview__image" alt={`${name} as ${state.picture.role}, ${state.picture.version}`}
                src={`data:${state.picture.mediaType};base64,${state.picture.image}`} />
              <p className="muted">{state.picture.note} ({state.picture.milliseconds} ms; the picture is not stored.)</p>
            </>
          )}
        </>
      )}
    </div>
  );
}
