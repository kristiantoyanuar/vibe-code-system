import type { ExperienceSection, RequirementExperience } from "./api";
import { ComponentTree } from "./RequirementComponentTree";

const sections: Record<ExperienceSection, { title: string; fields: Record<string, string> }> = {
  ux: {
    title: "UX requirements",
    fields: {
      userGoal: "User and goal",
      entryExit: "Entry and exit",
      taskFlow: "Task flow",
      exceptionsRecovery: "Exceptions and recovery",
      accessibilityContext: "Accessibility and context",
    },
  },
  ui: {
    title: "UI requirements",
    fields: {
      information: "Information",
      inputsActions: "Inputs and actions",
      roleRecordState: "Role and record state",
      screenStates: "Screen states",
      feedbackFocus: "Feedback and focus",
      responsiveBehavior: "Responsive behavior",
    },
  },
  design: {
    title: "Design specifications",
    fields: {
      screenReference: "Screen reference",
      layoutHierarchy: "Layout and hierarchy",
      componentsPatterns: "Components and patterns",
      visualStyling: "Visual styling",
      stateVariants: "State variants",
    },
  },
};

export function experienceChangeLabel(field: string) {
  if (field === "experience.ui.componentTree") return "UI requirements · Screen component tree";
  const [, group, key] = field.split(".");
  const section = sections[group as ExperienceSection];
  return section?.fields[key] ? `${section.title} · ${section.fields[key]}` : field;
}

export function ExperienceDetails({ experience, section }: { experience?: RequirementExperience; section: ExperienceSection }) {
  const { title, fields } = sections[section];
  const values = experience?.[section];
  const populated = Object.entries(fields).flatMap(([field, label]) => {
    const value = values?.[field];
    return typeof value === "string" && value ? [{ field, label, value }] : [];
  });
  const tree = section === "ui" ? experience?.ui?.componentTree : undefined;

  return (
    <section>
      <h3>{title}</h3>
      {!populated.length && !tree?.length && <p className="muted">No {section === "design" ? "design specifications" : title} recorded.</p>}
      {!!tree?.length && (
        <div className="requirement-experience__tree">
          <h4>Screen component tree</h4>
          <ComponentTree nodes={tree} />
        </div>
      )}
      {!!populated.length && (
        <dl className="requirement-experience__fields">
          {populated.map(({ field, label, value }) => (
            <div key={field}>
              <dt>{label}</dt>
              <dd className="text">{value}</dd>
            </div>
          ))}
        </dl>
      )}
    </section>
  );
}
