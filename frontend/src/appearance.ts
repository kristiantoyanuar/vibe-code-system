// How this installation looks, set through the MCP appearance tools (docs/customization-design.md).
export const appearance = { appName: "Super Engineer" };

/** Reads the settings, before anything is shown. Where that fails or takes long, the defaults stay. */
export async function loadAppearance() {
  try {
    const response = await fetch("/api/appearance", { signal: AbortSignal.timeout(3000) });
    if (response.ok) Object.assign(appearance, await response.json());
  } catch {
    // The page works without them.
  }
}
