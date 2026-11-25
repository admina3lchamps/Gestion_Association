/**
 * Date de prise de vue d'une photo JPEG, lue dans ses métadonnées EXIF (« DateTimeOriginal », sinon « DateTime »), au
 * format ISO local « AAAA-MM-JJTHH:MM:SS ». null pour un autre format, ou sans date lisible.
 * Seul le début du fichier est lu (les métadonnées précèdent l'image).
 */
export async function exifDate(file: Blob): Promise<string | null> {
  try {
    const view = new DataView(await file.slice(0, 256 * 1024).arrayBuffer());
    if (view.byteLength < 4 || view.getUint16(0) !== 0xffd8) {
      return null;
    }
    let offset = 2;
    while (offset + 4 <= view.byteLength) {
      const marker = view.getUint16(offset);
      const length = view.getUint16(offset + 2);
      if ((marker & 0xff00) !== 0xff00 || length < 2) {
        return null;
      }
      // APP1 « Exif\0\0 » : en-tête TIFF 6 octets plus loin
      if (marker === 0xffe1 && offset + 10 <= view.byteLength && view.getUint32(offset + 4) === 0x45786966) {
        return tiffDate(view, offset + 10, Math.min(view.byteLength, offset + 2 + length));
      }
      // Début des données de l'image : plus de métadonnées après
      if (marker === 0xffda) {
        return null;
      }
      offset += 2 + length;
    }
  } catch {
    // fichier illisible : pas de date
  }
  return null;
}

function tiffDate(view: DataView, tiff: number, end: number): string | null {
  if (tiff + 8 > end) {
    return null;
  }
  const little = view.getUint16(tiff) === 0x4949;
  const u16 = (at: number) => view.getUint16(at, little);
  const u32 = (at: number) => view.getUint32(at, little);
  /** Valeur d'une étiquette de type texte dans un répertoire : position de la chaîne, ou -1. */
  const entry = (dir: number, tag: number): { type: number; count: number; value: number } | null => {
    if (dir + 2 > end) {
      return null;
    }
    const count = u16(dir);
    for (let i = 0; i < count; i++) {
      const at = dir + 2 + i * 12;
      if (at + 12 > end) {
        return null;
      }
      if (u16(at) === tag) {
        return { type: u16(at + 2), count: u32(at + 4), value: u32(at + 8) };
      }
    }
    return null;
  };
  const text = (e: { type: number; count: number; value: number } | null): string | null => {
    if (!e || e.type !== 2 || e.count < 19 || tiff + e.value + 19 > end) {
      return null;
    }
    let s = '';
    for (let i = 0; i < 19; i++) {
      s += String.fromCharCode(view.getUint8(tiff + e.value + i));
    }
    const m = /^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})$/.exec(s);
    if (!m) {
      return null;
    }
    // Certains appareils écrivent une date impossible (mois 13, tout à zéro) : elle est ignorée, la date du fichier sert alors
    const [year, month, day, hour, minute, second] = m.slice(1).map(Number);
    const date = new Date(year, month - 1, day, hour, minute, second);
    const real = year >= 1990 && date.getFullYear() === year && date.getMonth() === month - 1 && date.getDate() === day
      && hour < 24 && minute < 60 && second < 60;
    return real ? `${m[1]}-${m[2]}-${m[3]}T${m[4]}:${m[5]}:${m[6]}` : null;
  };
  const ifd0 = tiff + u32(tiff + 4);
  const exifPointer = entry(ifd0, 0x8769);
  const original = exifPointer ? text(entry(tiff + exifPointer.value, 0x9003)) : null;
  return original ?? text(entry(ifd0, 0x0132));
}
