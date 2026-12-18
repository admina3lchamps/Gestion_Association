import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

// Ne jamais produire d'import à partir du texte du fichier de configuration.
const screens = {
  comptabilite: { 'bureau:accounting': ['tabs/accounting-tab', 'AccountingTabComponent'] },
  stock: { 'resources:stocks': ['tabs/stocks-tab', 'StocksTabComponent'] },
  notes: { 'resources:notes': ['tabs/notes-tab', 'NotesTabComponent'] },
  photos: {
    'comms:photos': ['tabs/photos-tab', 'PhotosTabComponent'],
    'dialog:viewer': ['dialogs/photo-viewer', 'PhotoViewerComponent'],
    'dialog:upload': ['dialogs/photo-upload-dialog', 'PhotoUploadDialogComponent'],
    'dialog:editor': ['dialogs/photo-editor', 'PhotoEditorComponent'],
    'dialog:collage': ['dialogs/photo-collage', 'PhotoCollageComponent']
  },
  messagerie: {
    'comms:chat': ['pages/chat-page', 'ChatPageComponent'],
    'dialog:share': ['dialogs/chat-share-dialog', 'ChatShareDialogComponent']
  },
  gym: { 'bureau:gym': ['tabs/gym-tab', 'GymTabComponent'] }
};

// La comptabilité charge son service avec son écran. Les autres ont aussi des
// consommateurs dans la coquille (favoris, liens, partage, retour du téléphone).
const services = { stock: 'Stocks', notes: 'Notes', photos: 'Photos', messagerie: 'Chat', gym: 'Gym' };
const options = new Map();
const lines = readFileSync(new URL('modules.conf', import.meta.url), 'utf8').split(/\r?\n/);
for (const [i, line] of lines.entries()) {
  const text = line.split('#', 1)[0].trim();
  if (!text) continue;
  const match = /^([a-z]+)\s*=\s*(yes|no)$/.exec(text);
  if (!match || !Object.hasOwn(screens, match[1]) || options.has(match[1])) {
    throw new Error(`modules.conf, ligne ${i + 1} : utilisez une seule fois chaque nom (${Object.keys(screens).join(', ')}) avec yes ou no.`);
  }
  options.set(match[1], match[2] === 'yes');
}

// Un import dynamique sous condition peut encore produire un fichier JavaScript.
// N'émettre que les imports retenus ; les autres services ne fournissent que leur type.
const enabled = key => options.get(key) ?? true;
const imports = [];
const injections = [];
const loaders = [];
if (Object.keys(services).some(enabled)) imports.push("import { inject } from '@angular/core';");
for (const [key, name] of Object.entries(services)) {
  const type = `${name}Service`;
  imports.push(`import ${enabled(key) ? '' : 'type '}{ ${type} } from '../src/app/services/${name.toLowerCase()}.service';`);
  injections.push(`export function inject${name}(): ${type} | null { return ${enabled(key) ? `inject(${type})` : 'null'}; }`);
}
for (const [key, entries] of Object.entries(screens)) {
  for (const [screen, [path, component]] of Object.entries(entries)) {
    const load = enabled(key) ? `() => import('../src/app/${path}.component').then(m => m.${component})` : 'null';
    loaders.push(`  '${screen}': ${load},`);
  }
}
mkdirSync(new URL('.angular/', import.meta.url), { recursive: true });
writeFileSync(new URL('.angular/modules.ts', import.meta.url),
  [...imports, ...injections, 'export const loaders = {', ...loaders, '};', ''].join('\n'));
console.log('Écrans facultatifs inclus :', Object.keys(screens).filter(enabled).join(', ') || 'aucun');
