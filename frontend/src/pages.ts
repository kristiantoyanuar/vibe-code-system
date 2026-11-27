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
