import type { ComponentText, RequirementComponent } from "./api";

const label = (key: string) => {
  const words = key.replace(/([a-z])([A-Z])/g, "$1 $2").toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
};

function TextFields({ values }: { values: ComponentText }) {
  return (
    <dl className="component-tree__fields">
      {Object.entries(values).map(([key, value]) => (
        <div key={key}>
          <dt>{label(key)}</dt>
          <dd className="text">{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function Item({ node }: { node: RequirementComponent }) {
  const groups = [
    ["Content", node.content],
    ["Visibility", node.visibility],
    ["Appearance", node.appearance],
    ["Layout", node.layout],
    ["Accessibility", node.accessibility],
    ["Repeat", node.repeat],
  ] as const;
  const hasDetails = groups.some(([, values]) => values) || node.states?.length || node.interactions?.length;
  const title = (
    <>
      <strong>{node.content?.label ?? node.id}</strong>{" "}
      <span className="muted">{node.type}{node.content?.label && <> · <code>{node.id}</code></>}</span>
    </>
  );

  return (
    <li>
      {hasDetails ? (
        <details>
          <summary>{title}</summary>
          <div className="component-tree__details">
            {groups.map(([name, values]) => values && (
              <div key={name}>
                <strong>{name}</strong>
                <TextFields values={values} />
              </div>
            ))}
            {!!node.states?.length && (
              <div>
                <strong>States</strong>
                {node.states.map(({ name, when, feedback, appearance }, index) => (
                  <div key={index} className="component-tree__rule">
                    <TextFields values={feedback ? { name, when, feedback } : { name, when }} />
                    {appearance && <><strong>Appearance in this state</strong><TextFields values={appearance} /></>}
                  </div>
                ))}
              </div>
            )}
            {!!node.interactions?.length && (
              <div>
                <strong>Interactions</strong>
                {node.interactions.map(({ trigger, when, effect }, index) => (
                  <div key={index} className="component-tree__rule">
                    <TextFields values={when ? { trigger, when, effect } : { trigger, effect }} />
                  </div>
                ))}
              </div>
            )}
          </div>
        </details>
      ) : <div className="component-tree__static">{title}</div>}
      {!!node.children?.length && <ComponentTree nodes={node.children} />}
    </li>
  );
}

export function ComponentTree({ nodes }: { nodes: RequirementComponent[] }) {
  return <ul className="component-tree">{nodes.map((node) => <Item key={node.id} node={node} />)}</ul>;
}

export function ComponentTreeSnapshot({ value, label }: { value: string | null; label: string }) {
  if (value === null) return null;
  const nodes = JSON.parse(value) as RequirementComponent[];
  return (
    <details>
      <summary>{label}</summary>
      <ComponentTree nodes={nodes} />
    </details>
  );
}
