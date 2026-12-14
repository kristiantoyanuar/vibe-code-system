import * as esbuild from "esbuild";
import { spawnSync } from "node:child_process";
import { readFile, realpath, writeFile } from "node:fs/promises";
import { dirname, extname, join, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";

const project = await realpath(process.cwd());
const modules = await realpath(fileURLToPath(new URL("./node_modules", import.meta.url)));
const read = async (file) => JSON.parse(await readFile(join(project, file), "utf8"));
const inside = (root, file) => {
  const path = relative(root, file);
  return path !== ".." && !path.startsWith(".." + sep) && resolve(root, path) === file;
};
const packageName = /^(?:@[a-z0-9][a-z0-9._-]*\/)?[a-z0-9][a-z0-9._-]*$/;

function checkDependencies(dependencies) {
  for (const [name, version] of Object.entries(dependencies ?? {})) {
    if (!packageName.test(name) || typeof version !== "string" || !/^[\d~^<>=.*| +v-]+(?:[a-z][a-z0-9.-]*)?$/i.test(version)) {
      throw new Error("Use npm registry versions for dependencies: " + name);
    }
  }
}

async function install() {
  const manifest = await read("package.json");
  const lock = await read("package-lock.json");
  if (lock?.lockfileVersion !== 3 || !lock.packages?.[""]) {
    throw new Error("package-lock.json must be an npm lockfile (version 3)");
  }
  if (Object.keys(manifest).some((key) => !["name", "version", "private", "dependencies"].includes(key))) {
    throw new Error("package.json accepts name, version, private and dependencies");
  }
  checkDependencies(manifest.dependencies);
  for (const [key, entry] of Object.entries(lock.packages)) {
    checkDependencies(entry.dependencies);
    checkDependencies(entry.devDependencies);
    checkDependencies(entry.peerDependencies);
    checkDependencies(entry.optionalDependencies);
    if (key === "") continue;
    const names = key.startsWith("node_modules/") ? key.slice(13).split("/node_modules/") : [];
    if (!names.length || !names.every((name) => packageName.test(name)) || entry.link || entry.inBundle ||
        !/^https:\/\/registry\.npmjs\.org\/[a-z0-9@._%/-]+\.tgz$/i.test(entry.resolved ?? "") ||
        !/^sha(?:256|384|512)-[A-Za-z0-9+/]+={0,2}$/.test(entry.integrity ?? "")) {
      throw new Error("Lockfile entries must be integrity-pinned npm registry tarballs: " + key);
    }
  }
  const npm = spawnSync(process.env.SCREEN_NPM || "npm", [
    "ci", "--ignore-scripts", "--no-audit", "--no-fund", "--no-progress", "--loglevel=error",
    "--userconfig=" + join(project, ".npm-user-config"),
    "--globalconfig=" + join(project, ".npm-global-config"),
    "--registry=https://registry.npmjs.org",
  ], { encoding: "utf8", maxBuffer: 128 * 1024, timeout: 75_000 });
  if (npm.error || npm.status !== 0) throw new Error(npm.error?.message ?? npm.stderr ?? "npm ci failed");
}

const loaders = {
  ".tsx": "tsx", ".ts": "ts", ".jsx": "jsx", ".js": "js", ".mjs": "js", ".cjs": "js",
  ".css": "css", ".json": "json", ".svg": "dataurl", ".png": "dataurl", ".jpg": "dataurl",
  ".jpeg": "dataurl", ".gif": "dataurl", ".webp": "dataurl", ".woff": "dataurl", ".woff2": "dataurl",
};

try {
  if (process.argv[2] === "locked") await install();
  const result = await esbuild.build({
    absWorkingDir: project,
    stdin: {
      contents: `
        import React from "react";
        import { createRoot } from "react-dom/client";
        import Screen from "./Screen.tsx";
        export function mount(element, app, ready, failed) {
          function Root() {
            React.useLayoutEffect(() => { ready(); }, []);
            return React.createElement(Screen, app);
          }
          const root = createRoot(element, {
            onUncaughtError: failed,
            onRecoverableError: failed,
          });
          root.render(React.createElement(Root));
          return () => root.unmount();
        }
      `,
      resolveDir: project,
    },
    bundle: true,
    write: false,
    minify: true,
    format: "esm",
    platform: "browser",
    jsx: "automatic",
    target: "es2022",
    outfile: "bundle.js",
    tsconfigRaw: {},
    nodePaths: [modules],
    define: { "process.env.NODE_ENV": '"production"' },
    logLevel: "silent",
    plugins: [{
      name: "screen sources",
      setup(build) {
        build.onResolve({ filter: /.*/ }, async (args) => {
          if (args.pluginData === "resolve") return;
          if (args.kind === "url-token" && args.path.startsWith("data:")) {
            return { path: args.path, external: true };
          }
          if (/^(?:\/|[a-z][a-z0-9+.-]*:)/i.test(args.path)) {
            return { errors: [{ text: "Import project files or npm packages: " + args.path }] };
          }
          const result = await build.resolve(args.path, {
            importer: args.importer, resolveDir: args.resolveDir, kind: args.kind, pluginData: "resolve",
          });
          if (result.errors.length) return { errors: result.errors };
          if (!result.path || result.external) return { errors: [{ text: "Cannot bundle " + args.path }] };
          const path = await realpath(result.path);
          if (!inside(project, path) && !inside(modules, path)) {
            return { errors: [{ text: "Import is outside the project: " + args.path }] };
          }
          return { path, namespace: "screen" };
        });
        build.onLoad({ filter: /.*/, namespace: "screen" }, async ({ path }) => {
          const loader = loaders[extname(path)];
          if (!loader) return { errors: [{ text: "Unsupported import: " + relative(project, path) }] };
          return { contents: await readFile(path), loader, resolveDir: dirname(path) };
        });
      },
    }],
  });
  const js = result.outputFiles.find((file) => file.path.endsWith(".js"))?.text;
  const css = result.outputFiles.find((file) => file.path.endsWith(".css"))?.text ?? "";
  if (!js || Buffer.byteLength(js) + Buffer.byteLength(css) > 5 * 1024 * 1024) {
    throw new Error("The compiled bundle must be at most 5 MiB");
  }
  await writeFile("bundle.output", JSON.stringify({ runtime: "inline", js, css }));
} catch (error) {
  const diagnostics = error.errors?.length ? await esbuild.formatMessages(error.errors, { kind: "error" }) : [error.message];
  process.stderr.write(diagnostics.join("\n").slice(0, 16000) + "\n");
  process.exitCode = 1;
}
