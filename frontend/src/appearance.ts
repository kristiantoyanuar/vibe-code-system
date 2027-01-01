// How this installation looks, set through the MCP appearance tools (docs/customization-design.md).
export const appearance = {
  appName: "Super Engineer",
  description: "",
  theme: "white",
  primaryColor: "",
  linkColor: "",
  backgroundColor: "",
  headerColor: "",
  sideMenuColor: "",
  signInColor: "",
  font: "plex",
  corners: "square",
  signInLayout: "centred",
  signInHeading: "Sign in",
  signInText: "",
  signInNotice: "",
  logo: "",
  favicon: "",
  signInImage: "",
  customCss: "",
};

/** The address of a stored picture. */
export const imageUrl = (id: string) => `/api/appearance/images/${id}`;

/** The Carbon theme whose text reads better on a colour: light text on a dark one, dark on a light one. */
export function themeOn(colour: string): "white" | "g100" {
  const [red, green, blue] = [1, 3, 5].map((at) => {
    const part = parseInt(colour.slice(at, at + 2), 16) / 255;
    return part <= 0.04045 ? part / 12.92 : ((part + 0.055) / 1.055) ** 2.4;
  });
  // Where white and black text contrast equally.
  return 0.2126 * red + 0.7152 * green + 0.0722 * blue < 0.179 ? "g100" : "white";
}

const darker = (colour: string, percent: number) => `color-mix(in srgb, ${colour} ${percent}%, black)`;

/** Puts the settings on the page. The values were checked when saved: colours are #rrggbb. */
function apply() {
  const { theme, font, corners, description } = appearance;
  const { primaryColor: primary, linkColor: link, backgroundColor: background } = appearance;
  const { headerColor: header, sideMenuColor: side } = appearance;
  document.body.classList.add(`cds--${theme}`);
  document.body.dataset.appearance = "";
  document.body.dataset.font = font;
  document.body.dataset.corners = corners;

  const rules: string[] = [];
  const page = "body[data-appearance]";
  if (background) rules.push(`${page} { --cds-background: ${background}; }`);
  if (link) {
    rules.push(`${page} { --cds-link-primary: ${link}; --cds-link-primary-hover: ${darker(link, 80)}; }`);
  }
  if (primary) {
    // Also inside the parts with a theme of their own, such as the header.
    rules.push(`${page}, ${page} :is(.cds--white, .cds--g10, .cds--g90, .cds--g100) {
      --cds-button-primary: ${primary};
      --cds-button-primary-hover: ${darker(primary, 85)};
      --cds-button-primary-active: ${darker(primary, 65)};
      --cds-interactive: ${primary};
      --cds-border-interactive: ${primary};
    }`);
  }
  if (header) rules.push(`${page} .cds--header { --cds-background: ${header}; }`);
  if (side) rules.push(`${page} .cds--side-nav { --cds-background: ${side}; }`);
  const style = document.createElement("style");
  style.textContent = rules.join("\n");
  document.head.append(style);

  // After the rules above, so that it has the last word.
  if (appearance.customCss) {
    const own = document.createElement("style");
    own.textContent = appearance.customCss;
    document.head.append(own);
  }

  if (appearance.favicon) {
    const icon = document.createElement("link");
    icon.rel = "icon";
    icon.href = imageUrl(appearance.favicon);
    document.head.append(icon);
  }

  if (description) {
    const tag = document.createElement("meta");
    tag.name = "description";
    tag.content = description;
    document.head.append(tag);
  }
}

/** Reads the settings, before anything is shown. Where that fails or takes long, the defaults stay. */
export async function loadAppearance() {
  try {
    const response = await fetch("/api/appearance", { signal: AbortSignal.timeout(3000) });
    if (response.ok) Object.assign(appearance, await response.json());
  } catch {
    // The page works without them.
  }
  apply();
}
