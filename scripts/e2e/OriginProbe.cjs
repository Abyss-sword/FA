"use strict";
const http = require("http");
const path = require("path");
const { chromium } = require(path.join(process.env.FA_PLAYWRIGHT_MODULES, "playwright-core"));

const captures = [];
const page = (title, extraHeaders) => '<!doctype html><html><body><h1>' + title + '</h1><form method="post" action="/submit"><input name="x" value="1"><button type="submit">go</button></form></body></html>';
const server = http.createServer((req, res) => {
  if (req.method === "POST" && req.url === "/submit") {
    captures.push({ origin: req.headers.origin || null, secFetchSite: req.headers["sec-fetch-site"] || null, referer: req.headers.referer || null });
    res.writeHead(200, { "Content-Type": "text/plain" });
    res.end("ok");
    return;
  }
  const noRef = req.url === "/noref";
  res.writeHead(200, { "Content-Type": "text/html", "Referrer-Policy": noRef ? "no-referrer" : "strict-origin-when-cross-origin" });
  res.end(page(noRef ? "noref" : "normal"));
});
server.listen(0, "127.0.0.1", async () => {
  const port = server.address().port;
  const browser = await chromium.launch({ executablePath: "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe", headless: true, args: ["--no-proxy-server"] });
  const context = await browser.newContext();
  const p = await context.newPage();
  for (const route of ["/normal", "/noref"]) {
    await p.goto("http://127.0.0.1:" + port + route);
    await p.click('form button');
    await p.waitForLoadState("domcontentloaded").catch(() => {});
  }
  await browser.close();
  server.close();
  console.log("CAPTURES=" + JSON.stringify(captures));
});
