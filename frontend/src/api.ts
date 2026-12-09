export type Me = { username: string; displayName: string; roles: string[]; mustChangePassword: boolean };

export type Role = { code: string; title: string };

/** One entry of the signed-in user's menu. The path is its module, from the top; the section is inside it. */
export type MenuEntry = {
  code: string;
  title: string;
  section: string | null;
  requirements: string[];
  path: { code: string; name: string }[];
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

export const menu = () => call<MenuEntry[]>("/api/menu");

export const roles = () => call<Role[]>("/api/roles");
