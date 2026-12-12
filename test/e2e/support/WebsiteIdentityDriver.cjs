#!/usr/bin/env node
"use strict";
/**
 * 3.4-C 官网（BFF 8090）真实浏览器身份驱动：
 * 启动外部 Chrome/Edge -> 官网 /login -> 真实 Keycloak 登录 -> 官网账号页，
 * 检查 HttpOnly Cookie、无 localStorage/sessionStorage 令牌、无 HTML 令牌泄漏，
 * 再经官网登出回到登录页。结果 JSON 交给 Java E2E 断言；不含密码/令牌。
 *
 * 环境变量：FA_WEBSITE_BASE / FA_BROWSER_USERNAME / FA_BROWSER_PASSWORD /
 *          FA_BROWSER_SCREENSHOT_DIR / FA_BROWSER_RESULT_FILE / FA_PLAYWRIGHT_MODULES /
 *          FA_BROWSER_EXPECTED_ACCOUNT_ID（可选，用于与桌面端 FA 账号比对）
 */
const fs = require("fs");
const os = require("os");
const path = require("path");
const { spawn } = require("child_process");

const ENV = process.env;
const base = (ENV.FA_WEBSITE_BASE || "http://127.0.0.1:8090").replace(/\/+$/, "");
const startedAt = Date.now();
const result = {
  ok: false,
  nodeVersion: process.version,
  browser: { product: null, executablePath: null, pid: null, headless: null },
  stages: {
    loginPageLoaded: false,
    loginSubmitted: false,
    accountPageReached: false,
    sessionAuthenticated: false,
    httpOnlySessionCookie: false,
    sameSiteLax: false,
    jsCookieHidden: false,
    noTokenInStorage: false,
    noTokenInHtml: false,
    meStatus: 0,
    sameCloudAccount: null,
    loggedOut: false,
    backToLogin: false
  },
  website: { base, accountId: null, maskedEmail: null },
  screenshots: {},
  durationMs: 0,
  error: null
};
let child = null;
let cdpBrowser = null;
let screenshotDir = null;
const TOKEN_PATTERN = /eyJ[A-Za-z0-9_-]{8,}\./;

function writeResult() {
  result.durationMs = Date.now() - startedAt;
  const json = JSON.stringify(result, null, 2);
  if (ENV.FA_BROWSER_RESULT_FILE) {
    try { fs.writeFileSync(ENV.FA_BROWSER_RESULT_FILE, json, "utf8"); } catch (e) { /* exit code covers it */ }
  }
  process.stdout.write("FA_WEBSITE_RESULT=" + JSON.stringify(result) + "\n");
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

function maskEmail(email) {
  if (!email || typeof email !== "string") return null;
  const at = email.indexOf("@");
  if (at <= 0) return email.slice(0, 1) + "***";
  return email.slice(0, 1) + "***" + email.slice(at);
}

async function main() {
  const username = ENV.FA_BROWSER_USERNAME;
  const password = ENV.FA_BROWSER_PASSWORD;
  if (!username || !password) throw new Error("missing-browser-inputs");
  const headless = ENV.FA_BROWSER_HEADLESS !== "0";
  result.browser.headless = headless;
  const timeoutMs = Number(ENV.FA_BROWSER_TIMEOUT_MS || "120000");
  screenshotDir = ENV.FA_BROWSER_SCREENSHOT_DIR || path.join(os.tmpdir(), "fa-e2e-web-shots");
  fs.mkdirSync(screenshotDir, { recursive: true });

  const executablePath = findBrowserExecutable();
  if (!executablePath) throw new Error("no-system-browser-found");
  result.browser.executablePath = executablePath;
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), "fa-e2e-web-chrome-"));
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
  child.stderr.on("data", () => { /* not persisted */ });
  if (!child.pid) throw new Error("browser-spawn-failed");

  const port = await waitForDevToolsPort(userDataDir, Math.min(30000, timeoutMs));
  const modules = ENV.FA_PLAYWRIGHT_MODULES;
  if (!modules) throw new Error("missing-playwright-modules");
  const { chromium } = require(path.join(modules, "playwright-core"));
  cdpBrowser = await chromium.connectOverCDP("http://127.0.0.1:" + port, { timeout: 30000 });
  result.browser.product = await cdpBrowser.version();
  const contexts = cdpBrowser.contexts();
  const context = contexts.length > 0 ? contexts[0] : await cdpBrowser.newContext({ viewport: { width: 1280, height: 900 } });
  const pages = context.pages();
  const page = pages.length > 0 ? pages[0] : await context.newPage();
  page.setDefaultTimeout(60000);
  try {
    const cdpSession = await context.newCDPSession(page);
    const versionInfo = await cdpSession.send("Browser.getVersion");
    if (versionInfo && versionInfo.product) result.browser.product = versionInfo.product;
    await cdpSession.detach().catch(() => {});
  } catch (e) { /* keep version */ }

  // 外部浏览器存活标记：Java 侧用 ProcessHandle 观察真实 OS 进程（登录期间浏览器仍在运行）。
  try {
    fs.writeFileSync(path.join(screenshotDir, "browser-started.json"), JSON.stringify({
      pid: child.pid,
      executablePath,
      product: result.browser.product,
      headless,
      startedAt: new Date().toISOString()
    }), "utf8");
  } catch (e) { /* Java falls back to process-tree observation */ }

  await page.goto(base + "/login?returnTo=/account", { waitUntil: "domcontentloaded", timeout: 45000 });
  await page.waitForSelector("#username", { state: "visible", timeout: 45000 });
  result.stages.loginPageLoaded = true;
  await page.screenshot({ path: path.join(screenshotDir, "website-keycloak-login.png"), fullPage: false });
  result.screenshots.login = path.join(screenshotDir, "website-keycloak-login.png");

  await page.fill("#username", username);
  if (!(await page.locator("#password").isVisible().catch(() => false))) {
    await page.press("#username", "Enter");
    await page.waitForSelector("#password", { state: "visible", timeout: 30000 });
  }
  await page.fill("#password", password);
  await page.click("#kc-login");
  result.stages.loginSubmitted = true;

  try {
    await page.waitForURL((u) => u.origin === base && u.pathname === "/account", { timeout: 60000 });
  } catch (waitError) {
    result.error = "website-account-page-not-reached";
    throw new Error(result.error);
  }
  result.stages.accountPageReached = true;
  await page.screenshot({ path: path.join(screenshotDir, "website-account.png"), fullPage: false });
  result.screenshots.account = path.join(screenshotDir, "website-account.png");

  const cookies = await context.cookies(base);
  const sessionCookie = cookies.find((c) => c.name === "fa_web_session");
  result.stages.httpOnlySessionCookie = !!(sessionCookie && sessionCookie.httpOnly === true);
  result.stages.sameSiteLax = !!(sessionCookie && String(sessionCookie.sameSite || "").toLowerCase() === "lax");
  const jsCookie = await page.evaluate(() => document.cookie || "");
  result.stages.jsCookieHidden = sessionCookie ? jsCookie.indexOf("fa_web_session") < 0 : false;

  const storage = await page.evaluate(() => {
    const collect = (storage) => {
      const rows = [];
      for (let i = 0; i < storage.length; i++) {
        const key = storage.key(i);
        rows.push([key, String(storage.getItem(key))]);
      }
      return rows;
    };
    return { local: collect(window.localStorage), session: collect(window.sessionStorage) };
  });
  const storageText = JSON.stringify(storage);
  result.stages.noTokenInStorage = !TOKEN_PATTERN.test(storageText)
    && !/access_token|refresh_token|id_token/i.test(storageText);

  const sessionInfo = await page.evaluate(async () => {
    const response = await fetch("/api/session", { credentials: "same-origin" });
    const text = await response.text();
    return { status: response.status, text };
  });
  let sessionJson = {};
  try { sessionJson = JSON.parse(sessionInfo.text); } catch (e) { sessionJson = {}; }
  result.stages.sessionAuthenticated = sessionInfo.status === 200 && sessionJson.authenticated === true;
  if (sessionJson && sessionJson.account) result.website.maskedEmail = maskEmail(sessionJson.account.email);
  const sessionLeaksToken = TOKEN_PATTERN.test(sessionInfo.text)
    || /access_token|refresh_token|id_token/i.test(sessionInfo.text);

  const me = await page.evaluate(async () => {
    const response = await fetch("/api/me", { credentials: "same-origin" });
    const text = await response.text();
    return { status: response.status, text };
  });
  result.stages.meStatus = me.status;
  let meJson = {};
  try { meJson = JSON.parse(me.text); } catch (e) { meJson = {}; }
  if (meJson && meJson.account) result.website.accountId = meJson.account.id || meJson.account.accountId || null;
  const meLeaksToken = TOKEN_PATTERN.test(me.text) || /access_token|refresh_token|id_token/i.test(me.text);

  const html = await page.content();
  result.stages.noTokenInHtml = !TOKEN_PATTERN.test(html)
    && !/access_token|refresh_token|id_token/i.test(html) && !sessionLeaksToken && !meLeaksToken;

  const expected = ENV.FA_BROWSER_EXPECTED_ACCOUNT_ID;
  if (expected) {
    result.stages.sameCloudAccount = result.website.accountId === expected;
  }

  let logoutApiStatus = 0;
  let logoutFormStatus = 0;
  let logoutOrigin = null;
  let logoutSecFetchSite = null;
  let logoutRedirectTarget = null;
  page.on("response", (response) => {
    try {
      if (response.request().method() !== "POST") return;
      const path = new URL(response.url()).pathname;
      if (path === "/api/logout") logoutApiStatus = response.status();
      if (path === "/logout") {
        logoutFormStatus = response.status();
        const headers = response.request().headers();
        logoutOrigin = headers["origin"] || null;
        logoutSecFetchSite = headers["sec-fetch-site"] || null;
        logoutRedirectTarget = response.headers()["location"] || null;
      }
    } catch (e) { /* ignore */ }
  });
  const logoutButton = page.locator('form[action="/logout"] button');
  const logoutClicked = (await logoutButton.count()) > 0;
  result.stages.loggedOut = false;
  if (logoutClicked) {
    const navigation = page.waitForNavigation({ waitUntil: "domcontentloaded", timeout: 30000 }).catch(() => null);
    await logoutButton.first().click();
    await navigation;
    await sleep(1000);
    result.stages.logoutApiStatus = logoutApiStatus;
    result.stages.logoutFormStatus = logoutFormStatus;
    result.stages.logoutOrigin = logoutOrigin;
    result.stages.logoutSecFetchSite = logoutSecFetchSite;
    result.stages.logoutRedirectTarget = logoutRedirectTarget ? logoutRedirectTarget.split("?")[0] : null;
    await page.goto(base + "/account", { waitUntil: "domcontentloaded", timeout: 30000 });
    try { await page.waitForURL((u) => u.pathname.startsWith("/login"), { timeout: 15000 }); } catch (e) { /* fallback below */ }
    await page.waitForLoadState("networkidle", { timeout: 10000 }).catch(() => {});
    const finalUrl = new URL(page.url());
    result.stages.urlAfterLogout = finalUrl.origin + finalUrl.pathname;
    const loggedOutPage = await page.evaluate(() => {
      const bodyText = document.body ? document.body.innerText : "";
      const hasLoginLink = Array.from(document.querySelectorAll('a[href^="/login"]')).length > 0;
      const hasLogoutForm = document.querySelector('form[action="/logout"]') !== null;
      return { hasLoginLink, hasLogoutForm, showsLoggedOut: bodyText.includes("尚未登录") || bodyText.includes("Not signed in") };
    });
    result.stages.backToLogin = finalUrl.pathname.startsWith("/login")
      || (loggedOutPage.hasLoginLink && !loggedOutPage.hasLogoutForm)
      || loggedOutPage.showsLoggedOut;
    const afterLogout = await page.evaluate(async () => {
      const response = await fetch("/api/session", { credentials: "same-origin" });
      return { status: response.status, text: await response.text() };
    });
    result.stages.sessionAfterLogoutAuthenticated = /"authenticated"\s*:\s*true/.test(afterLogout.text);
    result.stages.loggedOut = (logoutFormStatus === 303 || logoutApiStatus === 200)
      && afterLogout.status === 200 && /"authenticated"\s*:\s*false/.test(afterLogout.text);
    await page.screenshot({ path: path.join(screenshotDir, "website-login-after-logout.png"), fullPage: false });
    result.screenshots.loginAfterLogout = path.join(screenshotDir, "website-login-after-logout.png");
  }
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
