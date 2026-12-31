// Narrowing the test cases (docs/admin-information-architecture.md, section 3). Pure functions, checked by
// admin-frontend/checks/tests.check.ts.

import type { Coverage, Status, Tagged } from "./coverage.ts";

export type TestCase = {
  id: number;
  subject_kind: "service" | "screen";
  subject: string;
  kind: "java" | "scenario";
  locator: string;
  name: string;
  revision: number;
  proves: string[];
  status: Status;
  live_version: number;
  run_id: number | null;
  run_at: string | null;
  source: string | null;
  outcome: string | null;
  message: string | null;
};

export type CaseFilter = { text?: string; module?: string; release?: string; status?: string; kind?: string; code?: string };

/** The requirements behind a code: itself, or what the criterion verifies. */
function behind(data: Pick<Coverage, "requirements" | "criteria">): (code: string) => Tagged[] {
  const requirements = new Map(data.requirements.map((r) => [r.code, r]));
  const criteria = new Map(data.criteria.map((c) => [c.code, c]));
  return (code) => {
    const own = requirements.get(code);
    if (own) return [own];
    return (criteria.get(code)?.verifies ?? []).flatMap((v) => requirements.get(v) ?? []);
  };
}

export function filterCases(cases: TestCase[], data: Pick<Coverage, "requirements" | "criteria">, filter: CaseFilter): TestCase[] {
  const of = behind(data);
  const text = filter.text?.trim().toLowerCase();
  return cases.filter((c) => {
    if (filter.status && c.status !== filter.status) return false;
    if (filter.kind && c.kind !== filter.kind) return false;
    // A code keeps the cases that name it, or name a criterion that verifies it.
    if (filter.code && !c.proves.includes(filter.code) && !c.proves.some((p) => of(p).some((r) => r.code === filter.code))) return false;
    if (text && ![c.name, c.subject, ...c.proves].some((x) => x.toLowerCase().includes(text))) return false;
    if (filter.module || filter.release) {
      return c.proves.flatMap(of).some(
        (r) =>
          (!filter.module || (filter.module === "SHARED" ? !r.module : r.module === filter.module || r.module_parent === filter.module)) &&
          (!filter.release || (filter.release === "none" ? !r.release : r.release === filter.release)),
      );
    }
    return true;
  });
}
