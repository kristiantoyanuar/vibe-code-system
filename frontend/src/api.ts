export type Me = { username: string; displayName: string; roles: string[]; mustChangePassword: boolean };

export type Role = { code: string; title: string };

/** One entry of the signed-in user's menu. The path is its module, from the top; the section is inside it. */
export type MenuEntry = {
  code: string;
  title: string;
  section: string | null;
  /** The screen the entry opens; without one it opens a placeholder. */
  screen: string | null;
  requirements: string[];
  path: { code: string; name: string }[];
  /** A header entry's screen is in the top bar instead of the side menu. */
  place: "side" | "header";
  position: number;
};

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

// The browser sends the session cookie by itself. The app never keeps the token.
async function call<T>(path: string, body?: object): Promise<T> {
  const response = await fetch(
    path,
    body && { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) },
  ).catch(() => {
    throw new ApiError(0, "The server cannot be reached");
  });
  if (!response.ok) {
    const answer = await response.json().catch(() => undefined);
    throw new ApiError(response.status, answer?.message || `The server answered ${response.status}`);
  }
  return response.json() as Promise<T>;
}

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

/** Any call a screen makes: the user's own, with the cookie, to an address under /api/s/. */
export async function send(method: string, path: string, body?: unknown, redirect?: RequestRedirect): Promise<unknown> {
  const response = await fetch(path, {
    method,
    redirect,
    headers: body ? { "Content-Type": "application/json" } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  }).catch(() => {
    throw new ApiError(0, "The server cannot be reached");
  });
  const text = await response.text();
  let answer: unknown;
  try {
    answer = text ? JSON.parse(text) : undefined;
  } catch {
    answer = undefined; // not JSON: a plain answer has nothing to show
  }
  if (!response.ok) {
    const message = (answer as { message?: string } | undefined)?.message;
    throw new ApiError(response.status, message || `The server answered ${response.status}`);
  }
  return answer;
}

export type ScreenBundle = { js: string; css: string; runtime?: string };

/** The live page of a screen, if the signed-in user may see it. The draft is for a test sign-in only. */
export const screen = (name: string, draft = false) =>
  call<{ name: string; version: number | null; definition: unknown; bundle?: ScreenBundle }>(
    `/api/screens/${draft ? "draft" : "live"}/${encodeURIComponent(name)}`,
  );

export const menu = () => call<MenuEntry[]>("/api/menu");

export const roles = () => call<Role[]>("/api/roles");
