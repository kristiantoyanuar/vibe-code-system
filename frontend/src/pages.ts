// A page is named by the address after "#", so that no server setting is needed and reload keeps the page.
export const pages = {
  home: { hash: "", title: "Home" },
  password: { hash: "#password", title: "Change password" },
} as const;

export type Page = (typeof pages)[keyof typeof pages];

// A menu entry's page is "#m/" and its code. Which entries there are comes from the server.
export const menuHash = (code: string) => `#m/${code}`;

export const menuCodeAt = (hash: string) => (hash.startsWith("#m/") ? hash.slice(3) : undefined);

export const pageAt = (hash: string): Page => Object.values(pages).find((page) => page.hash === hash) ?? pages.home;

// A screen opened from another screen is "#s/" and its name, with the values it was given: "#s/journal-detail?id=5".
export const screenHash = (name: string, params: Record<string, string> = {}) => {
  const query = new URLSearchParams(params).toString();
  return `#s/${name}${query ? `?${query}` : ""}`;
};

// "draft=1" asks for the draft instead of the live page; only a test sign-in may read it (screen_preview). It is not a
// parameter of the screen, and a screen opened from this one is the live one.
export const screenAt = (hash: string): { name: string; params: Record<string, string>; draft: boolean } | undefined => {
  if (!hash.startsWith("#s/")) return undefined;
  const [name, query = ""] = hash.slice(3).split("?");
  const params = Object.fromEntries(new URLSearchParams(query));
  const draft = params.draft === "1";
  delete params.draft;
  return { name, params, draft };
};
