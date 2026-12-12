#!/usr/bin/env node
/**
 * Collect reproducible install / SBOM / license facts for the Pi sidecar PoC.
 * Outputs: sbom/install-facts.json, sbom/licenses.json, sbom/licenses-summary.md,
 *          sbom/npm-ls-all.json (via npm), and prints a concise summary.
 *
 * Read-only with respect to node_modules; writes only under sbom/.
 */
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdirSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "..");
const sbomDir = join(root, "sbom");
mkdirSync(sbomDir, { recursive: true });

function run(command, args, cwd = root) {
  try {
    return execFileSync(command, args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
  } catch (error) {
    return "ERROR: " + (error && error.message ? error.message : String(error));
  }
}

function dirSize(dir) {
  let bytes = 0;
  let files = 0;
  const stack = [dir];
  while (stack.length > 0) {
    const current = stack.pop();
    let entries;
    try { entries = readdirSync(current, { withFileTypes: true }); } catch { continue; }
    for (const entry of entries) {
      const full = join(current, entry.name);
      if (entry.isSymbolicLink()) continue;
      if (entry.isDirectory()) { stack.push(full); continue; }
      try { bytes += statSync(full).size; files += 1; } catch { /* ignore */ }
    }
  }
  return { bytes, files };
}

const pkg = JSON.parse(readFileSync(join(root, "package.json"), "utf8"));
const lock = JSON.parse(readFileSync(join(root, "package-lock.json"), "utf8"));
const lockPackages = Object.keys(lock.packages || {}).filter((name) => name !== "");
const lockPackageSet = new Map();
for (const [key, meta] of Object.entries(lock.packages || {})) {
  if (key === "") continue;
  const name = key.replace(/^node_modules\//, "").replace(/\/node_modules\//g, ">");
  lockPackageSet.set(name, meta);
}

const nodeModules = join(root, "node_modules");
const total = dirSize(nodeModules);
const tsDir = dirSize(join(nodeModules, "typescript"));
const typesDir = dirSize(join(nodeModules, "@types"));

// package inventory: every package.json under node_modules (incl. nested installs)
const installed = new Map();
const queue = [nodeModules];
while (queue.length > 0) {
  const dir = queue.pop();
  let entries;
  try { entries = readdirSync(dir, { withFileTypes: true }); } catch { continue; }
  if (dir !== nodeModules) {
    try {
      const manifest = JSON.parse(readFileSync(join(dir, "package.json"), "utf8"));
      if (manifest.name && manifest.version) {
        installed.set(manifest.name + "@" + manifest.version, {
          name: manifest.name,
          version: manifest.version,
          license: typeof manifest.license === "string" ? manifest.license : JSON.stringify(manifest.license ?? manifest.licenses ?? "UNKNOWN"),
          dependencies: manifest.dependencies ? Object.keys(manifest.dependencies) : [],
        });
      }
    } catch { /* not a package dir */ }
  }
  for (const entry of entries) {
    if (!entry.isDirectory()) continue;
    if (entry.name === "node_modules") { queue.push(join(dir, entry.name)); continue; }
    if (dir === nodeModules) {
      if (entry.name.startsWith("@")) {
        for (const scoped of readdirSync(join(dir, entry.name), { withFileTypes: true })) {
          if (scoped.isDirectory()) queue.push(join(dir, entry.name, scoped.name));
        }
      } else {
        queue.push(join(dir, entry.name));
      }
    }
  }
}

const licenseGroups = {};
const nonPermissive = [];
const permissive = new Set(["MIT", "Apache-2.0", "ISC", "BSD-2-Clause", "BSD-3-Clause", "0BSD", "Unlicense", "CC0-1.0", "BlueOak-1.0.0", "Python-2.0", "WTFPL", "Zlib", "CC-BY-4.0"]);
for (const entry of installed.values()) {
  const key = entry.license;
  licenseGroups[key] = (licenseGroups[key] || 0) + 1;
  if (!permissive.has(key) && !key.startsWith("MIT") && !key.startsWith("Apache")) {
    nonPermissive.push(entry.name + "@" + entry.version + " (" + key + ")");
  }
}

const npmLsPath = join(sbomDir, "npm-ls-all.json");
const npmLs = run("cmd", ["/c", "npm ls --all --json"]);
let npmLsParsed = null;
try { npmLsParsed = JSON.parse(npmLs); } catch { npmLsParsed = { error: "npm ls returned non-JSON", raw: npmLs.slice(0, 2000) }; }
writeFileSync(npmLsPath, JSON.stringify(npmLsParsed, null, 2) + "\n");

const nodeRuntimeDir = join(process.env.ProgramFiles || "C:\\Program Files", "nodejs");
let nodeRuntimeSize = null;
try { nodeRuntimeSize = dirSize(nodeRuntimeDir); } catch { nodeRuntimeSize = null; }
const nodeExe = process.execPath;
const nodeExeSize = statSync(nodeExe).size;
const mainJs = join(root, "dist", "main.js");
const mainJsSize = statSync(mainJs).size;
const mainJsSha = createHash("sha256").update(readFileSync(mainJs)).digest("hex");

const facts = {
  collectedAt: new Date().toISOString(),
  project: { name: pkg.name, version: pkg.version, private: pkg.private === true, engines: pkg.engines },
  machine: {
    nodePath: nodeExe,
    nodeVersion: process.version,
    npmVersion: run("cmd", ["/c", "npm --version"]),
    platform: process.platform,
    arch: process.arch,
    os: run("cmd", ["/c", "ver"]),
    javaVersion: run("java", ["-version"]).split("\n")[0] || "unknown",
  },
  pinnedDependencies: pkg.dependencies,
  installedPackages: installed.size,
  lockfilePackages: lockPackages.length,
  nodeModules: {
    bytes: total.bytes,
    megabytes: Math.round((total.bytes / 1048576) * 10) / 10,
    files: total.files,
    typescriptBytes: tsDir.bytes,
    typesBytes: typesDir.bytes,
    productionApproxBytes: total.bytes - tsDir.bytes - typesDir.bytes,
    productionApproxMegabytes: Math.round(((total.bytes - tsDir.bytes - typesDir.bytes) / 1048576) * 10) / 10,
  },
  sidecarDist: { mainJsBytes: mainJsSize, mainJsSha256: mainJsSha },
  nodeRuntime: { installDir: nodeRuntimeDir, installBytes: nodeRuntimeSize ? nodeRuntimeSize.bytes : null, nodeExeBytes: nodeExeSize },
  licenses: { groups: licenseGroups, nonPermissive },
  installedList: [...installed.values()].sort((a, b) => a.name.localeCompare(b.name)),
};
writeFileSync(join(sbomDir, "install-facts.json"), JSON.stringify(facts, null, 2) + "\n");
writeFileSync(join(sbomDir, "licenses.json"), JSON.stringify({ licenses: licenseGroups, nonPermissive, packages: facts.installedList }, null, 2) + "\n");

const lines = [];
lines.push("# Pi Sidecar PoC - 依赖与许可证清单（自动生成）");
lines.push("");
lines.push("生成时间: " + facts.collectedAt);
lines.push("");
lines.push("- Node: " + facts.machine.nodePath + " (" + facts.machine.nodeVersion + ")");
lines.push("- npm: " + facts.machine.npmVersion);
lines.push("- 平台: " + facts.machine.platform + "/" + facts.machine.arch + " " + facts.machine.os);
lines.push("- 顶层固定依赖: " + Object.entries(pkg.dependencies).map(([n, v]) => n + "@" + v).join(", "));
lines.push("- 已安装包数量（node_modules 顶层+scope）: " + installed.size);
lines.push("- package-lock 包条目: " + lockPackages.length);
lines.push("");
lines.push("## 体积");
lines.push("");
lines.push("- node_modules 合计: " + facts.nodeModules.megabytes + " MB / " + facts.nodeModules.files + " 文件");
lines.push("- 其中 typescript: " + (tsDir.bytes / 1048576).toFixed(1) + " MB，@types: " + (typesDir.bytes / 1048576).toFixed(1) + " MB");
lines.push("- 生产近似体积（去掉 devDependencies）: " + facts.nodeModules.productionApproxMegabytes + " MB");
lines.push("- dist/main.js: " + mainJsSize + " bytes, sha256=" + mainJsSha);
if (nodeRuntimeSize) lines.push("- 本机 Node 运行时安装目录: " + nodeRuntimeDir + " = " + (nodeRuntimeSize.bytes / 1048576).toFixed(1) + " MB（生产打包需自带/裁剪）");
lines.push("");
lines.push("## 许可证分布");
lines.push("");
for (const [license, count] of Object.entries(licenseGroups).sort((a, b) => b[1] - a[1])) {
  lines.push("- " + license + ": " + count);
}
lines.push("");
lines.push("非宽松/需人工复核: " + (nonPermissive.length === 0 ? "无" : nonPermissive.join("; ")));
lines.push("");
lines.push("完整清单: sbom/licenses.json, sbom/install-facts.json, sbom/npm-ls-all.json");
writeFileSync(join(sbomDir, "licenses-summary.md"), lines.join("\n") + "\n");
console.log(lines.join("\n"));
