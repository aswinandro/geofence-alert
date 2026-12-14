// Browser checks of the console, run against an installed system (INSTALL.md):
//   1. Responsiveness: while the feed is replayed at 5x (3,000 assets, about 1,500 position
//      updates per second), pan and zoom the map and use the alert panel; record every
//      main-thread task over 50 ms (Long Tasks API) and the longest gap between frames.
//   2. Requests to another host: every request the page makes is recorded; any host other
//      than the console's is listed (the target: none).
//   3. Accessibility: axe-core WCAG 2.1 A/AA scan of sign-in, alert panel, zone list and asset
//      detail; claim and release an alert by keyboard only, checking where focus lands and that
//      it is visible (focus-colour pixels in a screenshot, for every Tab stop on the way); count
//      live-region announcements during the replay (must not flood).
//
//   cd tools/console-check && npm ci
//   CONSOLE_URL=http://localhost:8080 OPERATOR_USER=op01 OPERATOR_PASSWORD=... \
//   FEED_USER=feed FEED_PASSWORD=... FEED_FILE=/path/feed.ndjson.gz REPLAY_PY=../../data/replay.py \
//   [CHROME=/path/to/chrome] [SPEED=5] node check.mjs
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import fs from 'node:fs';
import { chromium } from 'playwright-core';

const require = createRequire(import.meta.url);
const env = (name, fallback) => {
  const v = process.env[name] ?? fallback;
  if (v === undefined) throw new Error(`set ${name}`);
  return v;
};
const BASE = env('CONSOLE_URL', 'http://localhost:8080');
const CHROME = env(
  'CHROME',
  process.platform === 'win32'
    ? 'C:/Program Files/Google/Chrome/Application/chrome.exe'
    : process.platform === 'darwin'
      ? '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
      : '/usr/bin/google-chrome',
);
const SPEED = env('SPEED', '5');
const AXE = fs.readFileSync(require.resolve('axe-core/axe.min.js'), 'utf8');
const report = { external: [], axe: {}, keyboard: {}, profile: {}, announcements: [] };

const browser = await chromium.launch({ executablePath: CHROME, headless: process.env.HEADED ? false : true });
// bypassCSP: only so the axe scanner can be injected; the console's own CSP (script-src 'self')
// otherwise blocks injected scripts, as it should.
const page = await browser.newPage({ viewport: { width: 1600, height: 900 }, bypassCSP: true });
const origin = new URL(BASE).host;
page.on('request', (r) => {
  const host = new URL(r.url()).host;
  if (host && host !== origin && !r.url().startsWith('data:') && !r.url().startsWith('blob:')) {
    report.external.push(r.url());
  }
});

async function axe(name) {
  await page.addScriptTag({ content: AXE });
  const result = await page.evaluate(async () =>
    // eslint-disable-next-line no-undef
    axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } }),
  );
  report.axe[name] = {
    passes: result.passes.length,
    violations: result.violations.map((v) => ({ id: v.id, impact: v.impact, nodes: v.nodes.length, help: v.help })),
    incomplete: result.incomplete.map((v) => v.id),
  };
}

// ---- sign in ---------------------------------------------------------------------------------
await page.goto(BASE);
await page.getByLabel('Username').waitFor();
await axe('sign-in');
await page.getByLabel('Username').fill(env('OPERATOR_USER'));
await page.getByLabel('Password').fill(env('OPERATOR_PASSWORD'));
await page.keyboard.press('Enter');
await page.locator('.map canvas').waitFor({ timeout: 30_000 });
await page.waitForTimeout(3_000);
// The canvas exists even when the map has no size (a CSS override once left it 0 px tall, and the
// profile then measured an empty map). Fail unless the map really fills its area.
const mapBox = await page.locator('.map').boundingBox();
if (!mapBox || mapBox.width < 300 || mapBox.height < 300) {
  throw new Error(`map is not visible: ${JSON.stringify(mapBox)}`);
}
await axe('console: alert panel');
await page.getByRole('tab', { name: 'Zones and assets' }).click();
await page.waitForTimeout(500);
await axe('console: zone list');
await page.getByRole('tab', { name: 'Alerts' }).click();

// Announcements of the polite live region, timestamped.
await page.evaluate(() => {
  const region = document.querySelector('p.sr-only[role="status"][aria-live="polite"]');
  window.__announcements = [];
  if (region) {
    new MutationObserver(() => {
      const text = region.textContent ?? '';
      if (text.trim()) window.__announcements.push({ at: Date.now(), text });
    }).observe(region, { childList: true, characterData: true, subtree: true });
  }
});

// ---- replay at SPEED while interacting ---------------------------------------------------------
await page.evaluate(() => {
  window.__profile = { tasks: [], gaps: [], frames: 0 };
  new PerformanceObserver((list) => {
    for (const e of list.getEntries()) window.__profile.tasks.push(Math.round(e.duration));
  }).observe({ type: 'longtask' });
  let last = performance.now();
  const frame = (t) => {
    const gap = t - last;
    last = t;
    window.__profile.frames++;
    if (gap > 50) window.__profile.gaps.push(Math.round(gap));
    if (!window.__profileStop) requestAnimationFrame(frame);
  };
  requestAnimationFrame(frame);
});

const replay = spawn(
  'python',
  ['-I', env('REPLAY_PY'), '--file', env('FEED_FILE'), '--speed', SPEED, '--username', env('FEED_USER'), '--base-url', BASE],
  { env: { ...process.env, FEED_PASSWORD: env('FEED_PASSWORD') }, stdio: ['ignore', 'pipe', 'pipe'] },
);
let replayOut = '';
replay.stdout.on('data', (d) => (replayOut += d));
replay.stderr.on('data', (d) => (replayOut += d));
const replayDone = new Promise((resolve) => replay.on('exit', resolve));
const t0 = Date.now();

const map = page.locator('.map');
const box = await map.boundingBox();
const cx = box.x + box.width / 2;
const cy = box.y + box.height / 2;
let running = true;
replayDone.then(() => (running = false));
let round = 0;
const interactions = { pans: 0, zooms: 0, panelActions: 0, assetsOpened: 0 };
while (running) {
  round++;
  // Pan: drag across the map.
  await page.mouse.move(cx, cy);
  await page.mouse.down();
  await page.mouse.move(cx + 300 * (round % 2 ? 1 : -1), cy + 80, { steps: 15 });
  await page.mouse.up();
  interactions.pans++;
  // Zoom in and out with the wheel.
  for (let i = 0; i < 4; i++) {
    await page.mouse.wheel(0, round % 2 ? -240 : 240);
    await page.waitForTimeout(80);
    interactions.zooms++;
  }
  // Use the alert panel: switch filters, scroll the list.
  if (round % 3 === 0) {
    const filters = page.getByRole('group', { name: 'Show alerts' }).getByRole('button');
    const n = await filters.count();
    if (n > 0) {
      await filters.nth(round % n).click();
      interactions.panelActions++;
    }
    await page.locator('.alert-list').hover().catch(() => {});
    await page.mouse.wheel(0, 400);
  }
  // Open an asset from the panel.
  if (round % 5 === 0) {
    const show = page.locator('.alert-list button.button--quiet').first();
    if (await show.count()) {
      await show.click();
      interactions.assetsOpened++;
    }
  }
  await page.waitForTimeout(250);
}
const seconds = (Date.now() - t0) / 1000;
await replayDone;
const profile = await page.evaluate(() => {
  window.__profileStop = true;
  return { ...window.__profile, longTaskStatsSinceLoad: window.__longTasks };
});
const tasks = profile.tasks;
report.profile = {
  speed: `${SPEED}x`,
  seconds: Math.round(seconds),
  interactions,
  longTasksOver50ms: tasks.length,
  longTasksOver200ms: tasks.filter((d) => d > 200).length,
  longestTaskMs: tasks.length ? Math.max(...tasks) : 0,
  longTaskMsP95: tasks.length ? [...tasks].sort((a, b) => a - b)[Math.floor(tasks.length * 0.95)] : 0,
  frames: profile.frames,
  averageFps: Math.round(profile.frames / seconds),
  frameGapsOver50ms: profile.gaps.length,
  longestFrameGapMs: profile.gaps.length ? Math.max(...profile.gaps) : 0,
  replay: replayOut.trim().split('\n').slice(-2),
};
report.announcements = await page.evaluate(() => window.__announcements);

// Self-test of the measurement: a deliberate 250 ms block must be reported as a long task,
// otherwise "no long tasks" above would mean nothing.
report.profile.observerSelfTest = await page.evaluate(async () => {
  const before = window.__profile.tasks.length;
  // Scheduled as a page task: a block inside this evaluate call itself (a DevTools task) is not
  // reported by the Long Tasks API.
  setTimeout(() => {
    const start = performance.now();
    while (performance.now() - start < 250) {
      // busy on purpose
    }
  }, 0);
  await new Promise((resolve) => setTimeout(resolve, 600));
  return { blockedMs: 250, detected: window.__profile.tasks.slice(before) };
});

// Asset detail (opened during the run) gets its own scan.
if (await page.locator('.asset-detail').count()) {
  await axe('console: asset detail');
}

// ---- keyboard only: claim the first open alert, then release it ------------------------------
// After a claim, focus moves to "Resolve…" (the next likely action); Tab reaches "Release".
await page.getByRole('group', { name: 'Show alerts' }).getByRole('button').first().click();
await page.locator('body').click({ position: { x: 5, y: 5 } }).catch(() => {});
await page.evaluate(() => document.activeElement?.blur());
// Visible focus is measured in the rendered page, not read from CSS: a screenshot of the focused
// element plus a 6 px margin, counting pixels of the console's focus colour (#fde047). A style
// check said "visible" for the map while its ring was cut off by overflow: hidden, and could not
// see that MapLibre replaces the ring of its zoom buttons.
const RING_MIN_PIXELS = 100;
async function ringPixels() {
  const vp = page.viewportSize();
  const box = await page.evaluate(() => {
    const r = document.activeElement.getBoundingClientRect();
    return { x: r.x, y: r.y, w: r.width, h: r.height };
  });
  const x = Math.max(0, box.x - 6);
  const y = Math.max(0, box.y - 6);
  const clip = { x, y, width: Math.min(vp.width - x, box.w + 12), height: Math.min(vp.height - y, box.h + 12) };
  if (clip.width <= 0 || clip.height <= 0) return 0;
  const png = (await page.screenshot({ clip })).toString('base64');
  return page.evaluate(async (src) => {
    const img = new Image();
    img.src = `data:image/png;base64,${src}`;
    await img.decode();
    const c = document.createElement('canvas');
    c.width = img.width;
    c.height = img.height;
    const ctx = c.getContext('2d');
    ctx.drawImage(img, 0, 0);
    const d = ctx.getImageData(0, 0, c.width, c.height).data;
    let n = 0;
    for (let i = 0; i < d.length; i += 4) {
      if (d[i] > 235 && d[i + 1] > 205 && d[i + 1] < 240 && d[i + 2] < 110) n++;
    }
    return n;
  }, png);
}
const focusInfo = async () => {
  const f = await page.evaluate(() => {
    const el = document.activeElement;
    if (!el || el === document.body) return null;
    return {
      tag: el.tagName.toLowerCase(),
      text: (el.textContent ?? '').trim().slice(0, 40),
      label: el.getAttribute('aria-label'),
    };
  });
  if (!f) return null;
  f.ringPixels = await ringPixels();
  f.visibleFocus = f.ringPixels >= RING_MIN_PIXELS;
  return f;
};
let tabs = 0;
let found = null;
const notVisible = [];
while (tabs < 300) {
  await page.keyboard.press('Tab');
  tabs++;
  const f = await focusInfo();
  if (f && f.tag === 'canvas') report.keyboard.mapFocusVisible = f.visibleFocus;
  if (f && !f.visibleFocus) notVisible.push(`${f.tag} ${f.label ?? f.text}`);
  if (f && f.tag === 'button' && f.text === 'Claim') {
    found = f;
    break;
  }
}
report.keyboard.tabsToFirstClaim = found ? tabs : null;
report.keyboard.stopsWithoutVisibleFocus = notVisible;
report.keyboard.claimButtonFocusVisible = found?.visibleFocus ?? false;
if (found) {
  await page.keyboard.press('Enter');
  await page.waitForTimeout(1500);
  const afterClaim = await focusInfo();
  report.keyboard.focusAfterClaim = afterClaim;
  if (afterClaim?.text === 'Resolve…') {
    await page.keyboard.press('Tab');
    report.keyboard.focusAfterTab = await focusInfo();
    await page.keyboard.press('Enter');
    await page.waitForTimeout(1500);
    report.keyboard.focusAfterRelease = await focusInfo();
  }
}

await browser.close();
console.log(JSON.stringify(report, null, 2));
