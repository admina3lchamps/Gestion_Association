// Captures d'écran de la section « Aperçu » du README (docs/captures/*.png), à refaire après une évolution visible
// de l'interface. Elles montrent l'application générique et ses données d'exemple : le script refuse de continuer si
// le serveur affiche un autre nom que « Mon association » ou un autre logo que celui du dépôt.
//
//   1. serveur local sur une base NEUVE, sans réglage ORG_… ni fichier propre à une installation :
//        mkdir -p /tmp/asso-captures && rm -f /tmp/asso-captures/*
//        ORG_TEST_DB_URL="jdbc:h2:file:/tmp/asso-captures/local;DB_CLOSE_DELAY=-1;AUTO_SERVER=TRUE" \
//          ./scripts/dev/run-local.sh --port 18088
//   2. depuis un dossier où « npm install puppeteer-core » a été fait (.github/skills/app-verification-ui/SKILL.md) :
//        node <dépôt>/scripts/dev/captures-readme.mjs
//      Autres adresses : ORG_BASE=http://localhost:9000 CHROME=/usr/bin/chromium SHOTS=/tmp/essai node …
//   3. REGARDER chaque image avant de la commiter : écran chargé, lisible, rien d'une association réelle.
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const REPO = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const BASE = process.env.ORG_BASE ?? 'http://localhost:18088';
const CHROME = process.env.CHROME ?? '/usr/bin/google-chrome-stable';
const SHOTS = process.env.SHOTS ?? path.join(REPO, 'docs/captures');

// puppeteer-core n'est pas une dépendance du dépôt : il est cherché dans le dossier d'où le script est lancé
const puppeteerModule = createRequire(path.join(process.cwd(), 'captures.js'))('puppeteer-core');
const puppeteer = puppeteerModule.default ?? puppeteerModule;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const DESKTOP = { width: 1280, height: 800 };
const PHONE = { width: 360, height: 740, deviceScaleFactor: 2, isMobile: true, hasTouch: true };
const GENERIC_NAME = 'Mon association';
// Membres des données d'exemple (V2__initial_data.sql) auxquels relier les comptes simulés, pour que l'Accueil
// affiche « Mes tâches » ; le nom du membre remplace aussi « Test bureau » et « Test membre ».
const MEMBERS = { bureau: { personId: 5, name: 'Odile' }, membre: { personId: 8, name: 'Karine' } };

const fail = (message) => {
  console.error('✗ ' + message);
  process.exit(1);
};

const browser = await puppeteer.launch({ executablePath: CHROME, args: ['--no-sandbox'] });

/** Ferme les fenêtres affichées à l'ouverture de l'application (messages du bureau, « Mes tâches »). */
async function closeStartup(page) {
  for (let i = 0; i < 4; i++) {
    await page.evaluate(() => document.querySelector('.modal-backdrop .modal-close')?.click());
    await sleep(200);
  }
}

/**
 * Session d'un compte simulé dans son propre contexte de navigateur, animations coupées : le compte choisit
 * « Réduites » pour cet appareil (Paramètres › Apparence). Demander au navigateur de réduire les animations ne
 * suffit pas : sans choix, l'application les joue (réglage de départ « Activées »), et la vague du message d'accueil
 * serait saisie en cours de route.
 */
async function session(as, viewport, dark = false) {
  const context = await browser.createBrowserContext();
  const page = await context.newPage();
  await page.setViewport(viewport);
  await page.emulateMediaFeatures([
    { name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' },
    { name: 'prefers-reduced-motion', value: 'reduce' }
  ]);
  page.on('pageerror', (e) => console.log(`ERREUR[${as}]`, String(e).slice(0, 300)));
  await page.goto(`${BASE}/dev-login?as=${as}`, { waitUntil: 'networkidle0' });
  const still = await api(page, 'PUT', '/api/me/appearance', { device: viewport.isMobile ? 'mobile' : 'desktop', appearance: { motion: 'reduced' } });
  if (still.status !== 200) {
    fail(`compte « ${as} » : animations non réduites (réponse ${still.status})`);
  }
  await page.reload({ waitUntil: 'networkidle0' });
  await sleep(800);
  if (!(await page.evaluate(() => document.documentElement.classList.contains('motion-reduce')))) {
    fail(`compte « ${as} » : le réglage « Réduites » n'est pas appliqué`);
  }
  await closeStartup(page);
  return page;
}

/** Appel de l'API avec la session et le jeton CSRF de la page : rend { status, body }. */
const api = (page, method, url, body) => page.evaluate(async (m, u, b) => {
  const token = document.cookie.split('; ').find((c) => c.startsWith('XSRF-TOKEN='))?.split('=')[1] ?? '';
  const response = await fetch(u, {
    method: m,
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': decodeURIComponent(token) },
    body: b === undefined ? undefined : JSON.stringify(b)
  });
  return { status: response.status, body: await response.json().catch(() => null) };
}, method, url, body);

/** Ouvre un écran, attend qu'il soit chargé (plus de requête, plus de squelette), puis l'enregistre. */
async function shot(page, hash, file, prepare) {
  await page.evaluate((h) => { location.hash = h; }, hash);
  await page.waitForNetworkIdle({ idleTime: 500 });
  if (prepare) {
    await prepare(page);
    await page.waitForNetworkIdle({ idleTime: 500 });
  }
  await sleep(800);
  const state = await page.evaluate(() => ({
    loading: document.querySelectorAll('.skeleton, .loading-box').length,
    windows: document.querySelectorAll('.modal-backdrop').length,
    toast: document.querySelector('.snackbar.show')?.textContent.trim() ?? '',
    overflow: document.documentElement.scrollWidth - window.innerWidth
  }));
  if (state.loading || state.windows || state.toast || state.overflow > 0) {
    fail(`${file} : écran pas prêt ${JSON.stringify(state)}`);
  }
  await page.screenshot({ path: path.join(SHOTS, file + '.png') });
  console.log('✓ ' + file + '.png');
}

/** Planning › Liste : déplie les catégories et les tâches de la première activité à venir. */
const unfoldNextActivity = (page) => page.evaluate(() => {
  const card = [...document.querySelectorAll('.ev-card')].find((c) => c.querySelector('.ev-date')?.textContent.includes('Dans'));
  [...(card?.querySelectorAll('button') ?? [])].find((b) => b.textContent.includes('Tout déplier'))?.click();
  // Smartphone : l'activité dépliée remonte en haut de l'écran
  if (window.innerWidth < 600) {
    card?.scrollIntoView({ block: 'start' });
  }
});

// ===================== Comptes =====================
const admin = await session('admin', DESKTOP);
const shownName = await admin.evaluate(() => document.querySelector('.side-sub')?.textContent.trim());
if (shownName !== GENERIC_NAME) {
  fail(`le serveur affiche « ${shownName} » et non « ${GENERIC_NAME} » : captures refusées (réglages d'une installation ?)`);
}
const shownLogo = await admin.evaluate(async () => {
  const bytes = new Uint8Array(await (await fetch(document.querySelector('.side-logo').src)).arrayBuffer());
  return btoa(String.fromCharCode(...bytes));
});
if (shownLogo !== fs.readFileSync(path.join(REPO, 'frontend/public/logo.png')).toString('base64')) {
  fail("le serveur n'affiche pas le logo du dépôt : captures refusées (fichiers d'une installation ?)");
}

// Un compte simulé n'existe pour les administrateurs qu'après avoir ouvert l'application
const desk = await session('bureau', DESKTOP);
const dark = await session('bureau', DESKTOP, true);
const phone = await session('membre', PHONE);
const links = (await api(admin, 'GET', '/api/member-links')).body;
for (const [role, { personId, name }] of Object.entries(MEMBERS)) {
  const account = links.accounts.find((a) => a.username.startsWith(role + '@'));
  const choice = links.choices.find((c) => c.personId === personId);
  if (!account || choice?.name !== name) {
    fail(`compte « ${role} » ou membre « ${name} » absent : base neuve attendue (données d'exemple)`);
  }
  const linked = await api(admin, 'PUT', `/api/member-links/${encodeURIComponent(account.username)}`, { personId, displayName: name });
  if (linked.status !== 200) {
    fail(`compte « ${role} » non relié à « ${name} » (réponse ${linked.status})`);
  }
}
for (const page of [desk, dark, phone]) {
  await page.reload({ waitUntil: 'networkidle0' });
  await sleep(800);
  await closeStartup(page);
}
const background = await dark.evaluate(() => getComputedStyle(document.body).backgroundColor.match(/\d+/g).slice(0, 3).map(Number));
if (Math.max(...background) > 80) {
  fail(`le thème sombre n'est pas appliqué (fond ${background})`);
}

// ===================== Captures =====================
fs.mkdirSync(SHOTS, { recursive: true });
await shot(desk, '#/home', 'accueil-ordinateur');
await shot(desk, '#/planning/list', 'planning-liste-ordinateur', unfoldNextActivity);
await shot(dark, '#/planning/timeline', 'planning-chronologie-sombre-ordinateur');
await shot(desk, '#/people/presences', 'presences-ordinateur');
await shot(phone, '#/home', 'accueil-smartphone');
await shot(phone, '#/planning/list', 'planning-smartphone', unfoldNextActivity);
await shot(phone, '#/resources/stocks', 'stocks-smartphone');

await browser.close();
console.log(`Captures enregistrées dans ${SHOTS} : à regarder une à une avant de les commiter.`);
