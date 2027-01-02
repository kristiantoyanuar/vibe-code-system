import { useEffect, useState } from "react";

export type Item = {
  code: string;
  type: string;
  title: string;
  status: string;
  version: number;
  needs_review: boolean;
  review_reason: string;
  module: string | null;
  priority: string | null;
  release: string | null;
};

/** A commit of the Git copy. `at` is in seconds; `subject` is what it published, such as "service journal". */
export type GitCommit = {
  id: string;
  at: number;
  title: string;
  note: string;
  codes: string[];
  subject: string;
  files: { path: string; change: string }[];
};
export type GitContent = { path: string; change: string; before: string | null; after: string | null };

export type Release = { code: string; name: string; position: number; requirements: number };

export type Change = {
  change: number;
  created_at: string;
  reason: string;
  entries: {
    entity: string;
    code: string;
    /** A requirement's title as it is now; null for everything else. */
    title: string | null;
    field: string;
    old_value: string | null;
    new_value: string | null;
    /** Set for a service's file: the values here are sizes, and this number reads the whole texts. */
    entry: number | null;
  }[];
};

export type Link = {
  from: string;
  relation: string;
  to: string;
  condition: string;
  status: string;
  version: number;
  needs_review: boolean;
  review_reason: string;
};

export type ExperienceSection = "ux" | "ui" | "design";
export type ComponentText = Record<string, string>;
export type RequirementComponent = {
  id: string;
  type: string;
  label?: string;
  binding?: string;
  actions?: string[];
  visibleWhen?: string;
  enabledWhen?: string;
  props?: Record<string, unknown>;
  content?: ComponentText;
  children?: RequirementComponent[];
  visibility?: { when: string };
  states?: { name: string; when: string; feedback?: string; appearance?: ComponentText }[];
  interactions?: { trigger: string; when?: string; effect: string }[];
  appearance?: ComponentText;
  layout?: ComponentText;
  accessibility?: Record<string, unknown>;
  repeat?: { source: string; key: string };
};
export type RequirementExperience = Partial<Record<ExperienceSection, Record<string, string | RequirementComponent[]>>> & {
  ui?: { componentTree?: RequirementComponent[] };
};

export type ItemDetail = Item & {
  description: string;
  experience?: RequirementExperience;
  links: (Link & { other_title: string })[];
  timeline: Change[];
  warnings: string[];
  // Only for business and functional requirements.
  needs?: Reached[];
  needed_by?: Reached[];
};

export type Reached = { code: string; title: string; status: string; direct: boolean };

export type Document = { type: string; name: string; latest_version: number };
export type DocumentVersion = { version: number; note: string; created_at: string };
export type DocumentContent = DocumentVersion & { name: string; content: string };

/**
 * Where the admin app's API is. nginx sends it to the main app's second port, which lets through only a signed-in
 * ADMIN. Signing in itself is the open /api/auth below.
 */
export const API = "/admin-api";

export type Me = { username: string; displayName: string; roles: string[]; mustChangePassword: boolean };

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

/** Sent when the API answers 401 or 403, so that the page asks who is signed in and shows the sign-in page. */
export const SESSION_LOST = "admin-session-lost";

// The browser sends the session cookie by itself. The app never keeps the token.
async function call<T>(path: string, body?: object, method = "POST"): Promise<T> {
  const response = await fetch(
    path,
    body && { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) },
  ).catch(() => {
    throw new ApiError(0, "The server cannot be reached");
  });
  if (!response.ok) {
    const answer = await response.json().catch(() => undefined);
    throw new ApiError(response.status, answer?.message || `The server answered ${response.status}`);
  }
  return response.json() as Promise<T>;
}

/** A change, for the few pages that make one. */
export const send = <T,>(method: "POST" | "PUT", path: string, body: object) =>
  call<T>(path, body, method).catch((error: ApiError) => {
    if (error.status === 401) dispatchEvent(new Event(SESSION_LOST));
    throw error;
  });

/** The signed-in user, or null when nobody is signed in. */
export const me = () =>
  call<Me>("/api/auth/me").catch((error: ApiError) => {
    if (error.status === 401) return null;
    throw error;
  });

export const signIn = (username: string, password: string) => call("/api/auth/login", { username, password });

export const signOut = () => call("/api/auth/logout", {});

export const changePassword = (currentPassword: string, newPassword: string) =>
  call("/api/auth/password", { currentPassword, newPassword });

/** Reads one API path. Nearly all the admin app does is read. */
export function useApi<T>(path: string | null, refresh: number) {
  const [state, setState] = useState<{ path: string | null; data?: T; error?: string }>({ path: null });

  useEffect(() => {
    if (!path) return;
    let current = true;
    fetch(path)
      .then(async (response) => {
        if (response.status === 401 || response.status === 403) dispatchEvent(new Event(SESSION_LOST));
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        return (await response.json()) as T;
      })
      .then((data) => current && setState({ path, data }))
      .catch((error: Error) => current && setState({ path, error: error.message }));
    return () => {
      current = false;
    };
  }, [path, refresh]);

  // Never show the answer for a previous path.
  return state.path === path ? state : { path };
}

export type FlowStep = { id: string; kind: "start" | "wait" | "action" | "fork" | "join" | "end"; action: string | null };
export type FlowLine = { id: string; from: string; to: string; condition: string | null; otherwise: boolean };
export type Route = { lines: string[]; backTo: string | null };
export type Flow = { steps: FlowStep[]; lines: FlowLine[]; routes: Route[]; moreRoutes: boolean };
export type ProcessFlow = { name: string; version: number; note: string; created_at: string; flow?: Flow; problem?: string };

export type Named = { name: string; definition: string };
export type Table = {
  name: string;
  rows: number;
  primaryKey: string[];
  columns: Named[];
  constraints: Named[];
  indexes: Named[];
  triggers: Named[];
};
/** A foreign key. 'single': at most one row can point at each target row. */
export type Relation = {
  name: string;
  from: string;
  fromColumns: string[];
  to: string;
  toColumns: string[];
  optional: boolean;
  single: boolean;
};
/** A view, function, sequence or type. */
export type Other = Named & { kind: string };
export type Schema = { tables: Table[]; relations: Relation[]; others: Other[] };

export type Service = { name: string; liveVersion: number | null; draftDiffers: boolean; problem?: string };
export type ServiceDetail = {
  name: string;
  liveVersion: number | null;
  problem?: string;
  /** What the running version offers, such as "GET /api/s/journal/journals". */
  apis: string[];
  actions: string[];
  versions: DocumentVersion[];
  /** File name to content, of the draft or of one version. */
  files: Record<string, string>;
};

export type Migration = { number: number; name: string; note: string; applied_at: string };
/** A link from a requirement to a version of what implements it. */
export type ImplementationLink = {
  code: string;
  title: string;
  kind: "migration" | "process" | "service" | "screen";
  name: string;
  version: number;
  note: string;
  created_at: string;
  /** What it names is still in use. */
  current: boolean;
  /** The requirement changed after it was linked. */
  outdated: boolean;
};
export type RequirementProgress = {
  code: string;
  progress: string;
  completion: { note: string; created_at: string } | null;
  links: ImplementationLink[];
};
export type ProgressRow = { code: string; progress: string; links: number };

export type User = {
  username: string;
  displayName: string;
  roles: string[];
  active: boolean;
  mustChangePassword: boolean;
  locked: boolean;
  lastLoginAt: string | null;
  createdAt: string;
};

/** One page of a table's rows, every value as text. */
export type Rows = { columns: string[]; rows: (string | null)[][]; total: number; offset: number; limit: number };

/** What an export holds (and, in the export file, manifest.json): the answer of /export/summary. */
export type BoxSummary = {
  format: number;
  createdAt: string;
  postgresMajor: number;
  platformMigration: string | null;
  counts: {
    requirements: number;
    links: number;
    modules: number;
    users: number;
    activeAdmins: number;
    processVersions: number;
    serviceVersions: number;
    migrations: number;
    appTables: Record<string, number>;
  };
  services: { name: string; version: number }[];
  processes: { name: string; version: number }[];
};

/** Where an import is. The open part of /import/status, which anybody may read. */
export type ImportState = {
  state: "idle" | "staging" | "staged" | "applying" | "done" | "failed";
  step: string;
};

/** A kept database: what an import replaced, and can bring back. */
export type PreviousDatabase = { name: string; replacedAt: string; bytes: number };

/** The staged file next to the live box. `file` and `live` are manifests, as in an export. */
export type StagedImport = { file: BoxSummary; live: BoxSummary; stagedAt: string; bytes: number };

export type ImportResult = {
  action: string;
  previousDatabase: string;
  signedOut: boolean;
  warnings: string[];
};

/** For an ADMIN, /import/status also has these. */
export type ImportStatus = ImportState & {
  busy?: string | null;
  error?: string | null;
  staged?: StagedImport | null;
  leftoverStagedDatabase?: boolean;
  previous?: PreviousDatabase[];
  maxBytes?: number;
  result?: ImportResult | null;
  problem?: string;
};

/** Sent with a text, so that the sign-in page can say why the user is there. */
export const SIGN_IN_NOTICE = "admin-sign-in-notice";

/** The text of an error answer: the application's own message, or the 503 of a box being replaced. */
export function errorText(status: number, body: string): string {
  try {
    const answer = JSON.parse(body);
    return answer.message || answer.error || `The server answered ${status}`;
  } catch {
    return `The server answered ${status}`;
  }
}

/**
 * A picture of a screen as a role sees it, made by the browser add-on. A POST, but it only reads: the add-on blocks
 * every request that is not a GET. Without the add-on the server answers 409 "no browser is installed here".
 */
export const screenPreview = (name: string, version: "live" | "draft", role: string, params: Record<string, string>) =>
  call<import("./screenRules").ScreenPreview>(`${API}/screens/${encodeURIComponent(name)}/preview`, { version, role, params });

export type Health = { browser?: "off" | "UP" | "DOWN" };
