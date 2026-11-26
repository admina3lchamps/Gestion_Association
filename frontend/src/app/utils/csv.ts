/**
 * Fichiers CSV (tableur) : lecture et écriture, utilisées par l'import / export des adhérents.
 *
 * Écriture : séparateur « ; » et encodage UTF-8 avec BOM, pour une ouverture directe dans Excel en français.
 * Lecture : séparateur détecté automatiquement (« ; », « , » ou tabulation), champs entre guillemets acceptés
 * (avec guillemets doublés et retours à la ligne à l'intérieur).
 */

/** Une valeur CSV, entre guillemets si elle contient un séparateur, un guillemet ou un retour à la ligne. */
function csvCell(value: string | number | null | undefined): string {
  const text = value === null || value === undefined ? '' : String(value);
  return /[;"\n\r]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
}

/** Contenu d'un fichier CSV (en-tête puis lignes), prêt à être téléchargé. */
export function toCsv(header: string[], rows: (string | number | null | undefined)[][]): string {
  return '\uFEFF' + [header, ...rows].map((r) => r.map(csvCell).join(';')).join('\r\n') + '\r\n';
}

/** Télécharge un texte comme fichier (ex. export CSV). */
export function downloadText(fileName: string, content: string, type = 'text/csv;charset=utf-8'): void {
  downloadBlob(fileName, new Blob([content], { type }));
}

/** Enregistre un contenu reçu du serveur comme fichier (ex. sauvegarde). */
export function downloadBlob(fileName: string, blob: Blob): void {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** Lit un fichier CSV : tableau de lignes, chaque ligne étant un tableau de valeurs (lignes vides ignorées). */
export function parseCsv(text: string): string[][] {
  const content = text.replace(/^\uFEFF/, '');
  const firstLine = content.split(/\r?\n/, 1)[0] ?? '';
  const separator = [';', '\t', ','].reduce((best, sep) =>
    firstLine.split(sep).length > firstLine.split(best).length ? sep : best, ';');
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = '';
  let quoted = false;
  for (let i = 0; i < content.length; i++) {
    const c = content[i];
    if (quoted) {
      if (c === '"' && content[i + 1] === '"') {
        cell += '"';
        i++;
      } else if (c === '"') {
        quoted = false;
      } else {
        cell += c;
      }
    } else if (c === '"' && cell === '') {
      quoted = true;
    } else if (c === separator) {
      row.push(cell);
      cell = '';
    } else if (c === '\n' || c === '\r') {
      if (c === '\r' && content[i + 1] === '\n') {
        i++;
      }
      row.push(cell);
      rows.push(row);
      row = [];
      cell = '';
    } else {
      cell += c;
    }
  }
  if (cell !== '' || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }
  return rows.filter((r) => r.some((v) => v.trim() !== ''));
}

/** Nom de colonne simplifié pour la comparaison : minuscules, sans accents ni ponctuation (« Prénom » → « prenom »). */
export function normalizeHeader(name: string): string {
  return name.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim();
}

/** Oui / non lu dans un fichier : oui, o, x, 1, vrai, true, yes, payé(e) → vrai. */
export function parseYesNo(value: string): boolean {
  return /^(oui|o|x|1|vrai|true|yes|y|payee?s?)$/.test(normalizeHeader(value));
}

/** Date lue dans un fichier (JJ/MM/AAAA, JJ-MM-AAAA ou AAAA-MM-JJ) au format AAAA-MM-JJ, null si vide ou invalide. */
export function parseDateFr(value: string): string | null {
  const v = value.trim();
  let m = /^(\d{1,2})[/.-](\d{1,2})[/.-](\d{4})$/.exec(v);
  if (m) {
    return isoDate(m[3], m[2], m[1]);
  }
  m = /^(\d{4})-(\d{2})-(\d{2})/.exec(v);
  return m ? isoDate(m[1], m[2], m[3]) : null;
}

/** AAAA-MM-JJ si ce jour existe au calendrier (pas de 31 février ni de mois 13), sinon null. */
function isoDate(year: string, month: string, day: string): string | null {
  const [y, mo, d] = [Number(year), Number(month), Number(day)];
  const date = new Date(Date.UTC(y, mo - 1, d));
  return date.getUTCFullYear() === y && date.getUTCMonth() === mo - 1 && date.getUTCDate() === d
    ? `${year}-${month.padStart(2, '0')}-${day.padStart(2, '0')}` : null;
}

/** Montant lu dans un fichier (« 15 », « 15,50 », « 15.50 € ») ; null si vide ou invalide. */
export function parseAmount(value: string): number | null {
  const v = value.replace(/[€\s]/g, '').replace(',', '.');
  return v && !isNaN(Number(v)) ? Number(v) : null;
}
