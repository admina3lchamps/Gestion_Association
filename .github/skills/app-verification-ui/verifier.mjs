// Modèle de scénario de vérification de l'interface de Gestion Association (voir SKILL.md du même dossier).
// À copier hors du dépôt, à côté d'un `npm install puppeteer-core axe-core`, puis à adapter :
//   node scenario.mjs                      (serveur local attendu sur http://localhost:18088)
//   ORG_BASE=http://localhost:9000 CHROME=/usr/bin/chromium node scenario.mjs
import puppeteer from 'puppeteer-core';
import fs from 'node:fs';
import { createRequire } from 'node:module';

const BASE = process.env.ORG_BASE ?? 'http://localhost:18088';
const CHROME = process.env.CHROME ?? '/usr/bin/google-chrome-stable';
const axeSource = fs.readFileSync(createRequire(import.meta.url).resolve('axe-core/axe.min.js'), 'utf8');

export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
export const DESKTOP = { width: 1366, height: 820 };
export const PHONE = { width: 360, height: 760, isMobile: true, hasTouch: true };

let failed = 0;
/** Note un résultat ; le script se termine en erreur si une vérification a échoué. */
export const check = (condition, label) => {
  if (!condition) {
    failed++;
  }
  console.log((condition ? '✓ ' : '✗ ') + label);
};

const browser = await puppeteer.launch({ executablePath: CHROME, args: ['--no-sandbox'] });

/** Ferme les fenêtres affichées à l'ouverture de l'application (messages du bureau, « Mes tâches »). */
export async function closeStartup(page) {
  for (let i = 0; i < 4; i++) {
    await page.evaluate(() => document.querySelector('.modal-backdrop .modal-close')?.click());
    await sleep(200);
  }
}

/** Session d'un compte simulé (admin, bureau, membre, invite) dans son propre contexte de navigateur. */
export async function session(as, viewport = DESKTOP) {
  const context = await browser.createBrowserContext();
  const page = await context.newPage();
  await page.setViewport(viewport);
  page.on('pageerror', (e) => console.log(`ERREUR[${as}]`, String(e).slice(0, 300)));
  page.on('dialog', (d) => d.accept());
  await page.goto(`${BASE}/dev-login?as=${as}`, { waitUntil: 'networkidle0' });
  await sleep(800);
  await closeStartup(page);
  return page;
}

/** Ouvre un écran : go(page, '#/planning/list'). */
export async function go(page, hash) {
  await page.evaluate((h) => { location.hash = h; }, hash);
  await sleep(1000);
}

/** Clique sur le premier élément du sélecteur dont le texte contient `text` ; faux s'il n'existe pas. */
export const clickText = (page, selector, text) => page.evaluate((s, t) => {
  const el = [...document.querySelectorAll(s)].find((e) => e.textContent.includes(t));
  el?.click();
  return !!el;
}, selector, text);

/** Saisit une valeur dans un champ lié par ngModel. */
export const fill = (page, selector, value) => page.evaluate((s, v) => {
  const el = document.querySelector(s);
  el.value = v;
  el.dispatchEvent(new Event('input', { bubbles: true }));
}, selector, value);

/** Appel de l'API avec la session et le jeton CSRF de la page : rend { status, body }. */
export const api = (page, method, url, body) => page.evaluate(async (m, u, b) => {
  const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
  const response = await fetch(u, {
    method: m,
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(token) },
    body: b === undefined ? undefined : JSON.stringify(b)
  });
  const text = await response.text();
  let parsed = text;
  try {
    parsed = JSON.parse(text);
  } catch {
    // réponse sans JSON
  }
  return { status: response.status, body: parsed };
}, method, url, body);

/** Accessibilité (WCAG 2.1 A et AA) et absence de débordement horizontal de l'écran affiché. */
export async function axe(page, label) {
  await page.evaluate(axeSource);
  const result = await page.evaluate(() => window.axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } }));
  check(result.violations.length === 0, `axe ${label} ` + JSON.stringify(result.violations.map((v) => [v.id, v.nodes.length, v.nodes[0].html.slice(0, 140)])));
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  check(overflow <= 0, `${label} : pas de débordement horizontal (${overflow})`);
}

// ===================== Scénario (exemple à remplacer) =====================
const desk = await session('admin', DESKTOP);
const phone = await session('membre', PHONE);

await go(desk, '#/planning/list');
check(await desk.evaluate(() => document.querySelectorAll('.ev-card').length > 0), 'ordinateur : le Planning affiche des activités');
await desk.screenshot({ path: 'planning-ordinateur.png' });
await axe(desk, 'Planning, ordinateur');

await go(phone, '#/planning/list');
await phone.screenshot({ path: 'planning-smartphone.png' });
await axe(phone, 'Planning, smartphone');

// Un refus se vérifie auprès du serveur, pas seulement par l'absence du bouton : le code attendu ET rien n'a changé
// (403 pour une règle d'accès ou un filtre, 403 ou 404 pour un service : voir SKILL.md, « Codes de refus »).
const before = (await api(phone, 'GET', '/api/settings')).body.readOnlyMode;
const refused = await api(phone, 'PUT', '/api/settings', { readOnlyMode: !before });
const after = (await api(phone, 'GET', '/api/settings')).body.readOnlyMode;
check(refused.status === 403 && after === before, `un membre ne modifie pas les réglages (réponse ${refused.status}, réglage inchangé)`);

await browser.close();
console.log(failed === 0 ? 'TOUT EST VERT' : `${failed} ÉCHEC(S)`);
process.exit(failed === 0 ? 0 : 1);
