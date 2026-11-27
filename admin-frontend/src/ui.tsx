export const TYPES: Record<string, string> = {
  business_requirement: "Business requirement",
  functional_requirement: "Functional requirement",
  business_rule: "Business rule",
  acceptance_criterion: "Acceptance criterion",
  question: "Question",
  non_functional: "Non-functional",
  role: "Role",
};

export const when = (value: string) => new Date(value.replace(" ", "T").replace(/\+00$/, "Z")).toLocaleString();

export function Status({ value }: { value: string }) {
  return <span className={`status ${value}`}>{value}</span>;
}

export function Message({ error, empty }: { error?: string; empty?: string }) {
  if (error) return <p className="error">Could not load: {error}</p>;
  return <p className="muted">{empty ?? "Loading..."}</p>;
}
