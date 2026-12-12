#!/usr/bin/env node
"use strict";
/**
 * 3.4-C 真实系统浏览器驱动（外部 Chrome/Edge 进程 + CDP，不内嵌 WebView）。
 *
 * 输入（环境变量，避免密码/授权 URL 出现在命令行）：
 *   FA_BROWSER_AUTH_URL        真实 Keycloak 授权 URL（含 state/challenge，不得记录）
 *   FA_BROWSER_USERNAME        测试账号
 *   FA_BROWSER_PASSWORD        测试密码
 *   FA_BROWSER_HEADLESS        "1" 无头 / "0" 有界面（默认 1）
 *   FA_BROWSER_EXECUTABLE      浏览器可执行文件（默认本机 Chrome，其次 Edge）
 *   FA_BROWSER_SCREENSHOT_DIR  截图输出目录
 *   FA_BROWSER_RESULT_FILE     结果 JSON 输出文件
 *   FA_BROWSER_TIMEOUT_MS      总超时（默认 120000）
 *   FA_PLAYWRIGHT_MODULES      playwright-core 的 node_modules 绝对路径
 *
 * 输出：stdout 一行 FA_BROWSER_RESULT=<json>，以及结果文件；不含密码/令牌/授权 URL 查询串。
 */
const fs = require("fs");
const os = require("os");
const path = require("path");
const { spawn } = require("child_process");

const ENV = process.env;
const startedAt = Date.now();
const result = {
  ok: false,
  nodeVersion: process.version,
  browser: { product: null, executablePath: null, pid: null, headless: null, userDataDir: null },
  stages: { devtoolsReady: false, loginPageLoaded: false, loginSubmitted: false, callbackReached: false },
  finalUrl: null,
  screenshots: {},
  durationMs: 0,
  error: null
};
let child = null;
let cdpBrowser = null;
let screenshotDir = null;

function writeResult() {
  result.durationMs = Date.now() - startedAt;
  const json = JSON.stringify(result, null, 2);
  const file = ENV.FA_BROWSER_RESULT_FILE;
  if (file) { try { fs.writeFileSync(file, json, "utf8"); } catch (e) { /* handled by exit code */ } }
  process.stdout.write("FA_BROWSER_RESULT=" + JSON.stringify(result) + "\n");
}

function sanitizeUrl(raw) {
  try { const u = new URL(raw); return u.origin + u.pathname; } catch (e) { return null; }
}

function findBrowserExecutable() {
  const configured = ENV.FA_BROWSER_EXECUTABLE;
  if (configured && fs.existsSync(configured)) return configured;
  const candidates = [
    "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
    "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
    "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
    "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"
  ];
  for (const c of candidates) { if (fs.existsSync(c)) return c; }
  return null;
}

function sleep(ms) { return new Promise((resolve) => setTimeout(resolve, ms)); }

async function waitForDevToolsPort(userDataDir, timeoutMs) {
  const portFile = path.join(userDataDir, "DevToolsActivePort");
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (fs.existsSync(portFile)) {
      const lines = fs.readFileSync(portFile, "utf8").split(/\r?\n/).filter(Boolean);
      if (lines.length >= 1 && /^[0-9]+$/.test(lines[0])) return Number(lines[0]);
    }
    if (child && child.exitCode !== null) throw new Error("browser-process-exited-early");
    await sleep(150);
  }
  throw new Error("devtools-port-timeout");
}

async function killBrowserTree(pid) {
  if (!pid) return;
  try {
    const killer = spawn("taskkill", ["/PID", String(pid), "/T", "/F"], { stdio: "ignore", windowsHide: true });
    await new Promise((resolve) => { killer.on("exit", resolve); killer.on("error", resolve); });
  } catch (e) { /* best effort */ }
}

function screenshotName(name) {
  return path.join(screenshotDir, name);
}

async function main() {
  const authUrl = ENV.FA_BROWSER_AUTH_URL;
  const username = ENV.FA_BROWSER_USERNAME;
  const password = ENV.FA_BROWSER_PASSWORD;
  if (!authUrl || !username || !password) throw new Error("missing-browser-inputs");
  const headless = ENV.FA_BROWSER_HEADLESS !== "0";
  result.browser.headless = headless;
  const timeoutMs = Number(ENV.FA_BROWSER_TIMEOUT_MS || "120000");
  screenshotDir = ENV.FA_BROWSER_SCREENSHOT_DIR || path.join(os.tmpdir(), "fa-e2e-shots");
  fs.mkdirSync(screenshotDir, { recursive: true });

  const executablePath = findBrowserExecutable();
  if (!executablePath) throw new Error("no-system-browser-found");
  result.browser.executablePath = executablePath;
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), "fa-e2e-chrome-"));
  result.browser.userDataDir = userDataDir;

  const args = [
    "--remote-debugging-port=0",
    "--user-data-dir=" + userDataDir,
    "--no-first-run",
    "--no-default-browser-check",
    "--disable-sync",
    "--disable-extensions",
    "--disable-component-update",
    "--disable-background-networking",
    "--disable-default-apps",
    "--no-proxy-server",
    "--password-store=basic",
    "--use-mock-keychain",
    "--window-size=1280,900",
    "about:blank"
  ];
  if (headless) args.unshift("--headless=new");
  child = spawn(executablePath, args, { stdio: ["ignore", "pipe", "pipe"], windowsHide: false });
  result.browser.pid = child.pid;
  child.stderr.on("data", () => { /* stderr intentionally not persisted */ });
  child.on("error", (e) => { result.error = "browser-spawn-failed:" + e.message; });
  if (!child.pid) throw new Error("browser-spawn-failed");

  const port = await waitForDevToolsPort(userDataDir, Math.min(30000, timeoutMs));
  result.stages.devtoolsReady = true;

  const modules = ENV.FA_PLAYWRIGHT_MODULES;
  if (!modules) throw new Error("missing-playwright-modules");
  const { chromium } = require(path.join(modules, "playwright-core"));
  cdpBrowser = await chromium.connectOverCDP("http://127.0.0.1:" + port, { timeout: 30000 });
  result.browser.product = await cdpBrowser.version();
  // 外部浏览器存活标记：Java 侧据此用 ProcessHandle 观察真实 OS 进程（登录期间浏览器仍在运行）。
  try {
    fs.writeFileSync(path.join(screenshotDir, "browser-started.json"), JSON.stringify({
      pid: child.pid,
      executablePath,
      product: result.browser.product,
      headless,
      startedAt: new Date().toISOString()
    }), "utf8");
  } catch (e) { /* Java falls back to process-tree observation */ }
  const contexts = cdpBrowser.contexts();
  const context = contexts.length > 0 ? contexts[0] : await cdpBrowser.newContext({ viewport: { width: 1280, height: 900 } });
  const pages = context.pages();
  const page = pages.length > 0 ? pages[0] : await context.newPage();
  page.setDefaultTimeout(60000);
  try {
    // CDP Browser.getVersion 返回规范 product（Chrome/<version>），playwright 的 version() 只返回版本号。
    const cdpSession = await context.newCDPSession(page);
    const versionInfo = await cdpSession.send("Browser.getVersion");
    if (versionInfo && versionInfo.product) result.browser.product = versionInfo.product;
    await cdpSession.detach().catch(() => {});
  } catch (e) { /* 保留 playwright 版本号 */ }

  const redirectUri = new URL(authUrl).searchParams.get("redirect_uri") || "http://127.0.0.1:49213/callback";
  const callbackUrl = new URL(redirectUri);
  const callbackBase = callbackUrl.origin + callbackUrl.pathname;

  await page.goto(authUrl, { waitUntil: "domcontentloaded", timeout: 45000 });
  await page.waitForSelector("#username", { state: "visible", timeout: 45000 });
  result.stages.loginPageLoaded = true;
  await page.screenshot({ path: screenshotName("keycloak-login-page.png"), fullPage: false });
  result.screenshots.loginPage = screenshotName("keycloak-login-page.png");

  await page.fill("#username", username);
  const passwordVisible = await page.locator("#password").isVisible().catch(() => false);
  if (!passwordVisible) {
    await page.press("#username", "Enter");
    await page.waitForSelector("#password", { state: "visible", timeout: 30000 });
  }
  await page.fill("#password", password);
  await page.click("#kc-login");
  result.stages.loginSubmitted = true;

  try {
    await page.waitForURL((u) => u.href.startsWith(callbackBase), { timeout: 60000 });
  } catch (waitError) {
    const errText = await page.locator("#input-error").textContent().catch(() => null);
    await page.screenshot({ path: screenshotName("login-failure.png"), fullPage: false }).catch(() => {});
    result.screenshots.failure = screenshotName("login-failure.png");
    result.error = "callback-not-reached" + (errText && errText.trim() ? ": " + errText.trim() : "");
    throw new Error(result.error);
  }
  result.stages.callbackReached = true;
  result.finalUrl = sanitizeUrl(page.url());
  await sleep(400);
  await page.screenshot({ path: screenshotName("callback-completed.png"), fullPage: false }).catch(() => {});
  result.screenshots.callback = screenshotName("callback-completed.png");
  result.ok = true;
}

(async () => {
  let exitCode = 0;
  try {
    await main();
  } catch (e) {
    result.ok = false;
    if (!result.error) result.error = String(e && e.message ? e.message : e);
    exitCode = 2;
  } finally {
    try { if (cdpBrowser) await cdpBrowser.close(); } catch (e) { /* ignore */ }
    if (child && child.exitCode === null) await killBrowserTree(child.pid);
    try { writeResult(); } catch (e) { process.stderr.write("writeResult-failed\n"); }
    try { if (result.browser.userDataDir) fs.rmSync(result.browser.userDataDir, { recursive: true, force: true, maxRetries: 2 }); } catch (e) { /* ignore */ }
    process.exit(exitCode);
  }
})();
