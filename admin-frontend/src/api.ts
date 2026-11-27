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

export type Release = { code: string; name: string; position: number; requirements: number };

export type Change = {
  change: number;
  created_at: string;
  reason: string;
  entries: { entity: string; code: string; field: string; old_value: string | null; new_value: string | null }[];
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

export type ItemDetail = Item & {
  description: string;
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

/** Reads one API path. Reading is all the admin app does. */
export function useApi<T>(path: string | null, refresh: number) {
  const [state, setState] = useState<{ path: string | null; data?: T; error?: string }>({ path: null });

  useEffect(() => {
    if (!path) return;
    let current = true;
    fetch(path)
      .then(async (response) => {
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
