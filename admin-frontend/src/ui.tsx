import { InlineLoading, InlineNotification, Tag } from "@carbon/react";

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

/** The tag colour of a requirement's status or of how far it is built. */
const COLOURS = {
  agreed: "green",
  complete: "green",
  "in progress": "blue",
  outdated: "warm-gray",
  draft: "gray",
  "not started": "cool-gray",
  dropped: "cool-gray",
} as const;

export function Status({ value }: { value: string }) {
  return (
    <Tag as="span" size="sm" type={COLOURS[value as keyof typeof COLOURS] ?? "gray"} className={value}>
      {value}
    </Tag>
  );
}

export function Warning({ title, text }: { title: string; text?: string }) {
  return <InlineNotification kind="warning" lowContrast hideCloseButton title={title} subtitle={text} />;
}

export function Message({ error, empty }: { error?: string; empty?: string }) {
  if (error) return <InlineNotification kind="error" lowContrast hideCloseButton title="Could not load:" subtitle={error} />;
  if (empty) return <p className="muted">{empty}</p>;
  return <InlineLoading description="Loading..." />;
}
