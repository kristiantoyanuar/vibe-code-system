// A page is named by the address after "#", so that no server setting is needed and reload keeps the page.
export const pages = {
  home: { hash: "", title: "Home" },
  password: { hash: "#password", title: "Change password" },
} as const;

export type Page = (typeof pages)[keyof typeof pages];

export const pageAt = (hash: string): Page => Object.values(pages).find((page) => page.hash === hash) ?? pages.home;
