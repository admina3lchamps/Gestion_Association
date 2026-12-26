// node scripts/dev/pays-ip.mjs <dossier des CSV et de leurs empreintes> (voir THIRD-PARTY-NOTICES.md)
import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';

const source = process.argv[2];
if (!source) throw new Error('Indiquez le dossier des fichiers user-country de sapics/ip-location-db.');

function table(version, width) {
  const name = `user-country-ipv${version}-num.csv`;
  const csv = readFileSync(join(source, name));
  const hash = createHash('sha256').update(csv).digest('hex');
  if (hash !== readFileSync(join(source, name + '.sha256'), 'utf8').trim().split(/\s+/)[0]) {
    throw new Error(`Empreinte incorrecte : ${name}`);
  }
  const starts = [], codes = [];
  function range(start, country) {
    if (country === codes.at(-1)) return;
    starts.push(start);
    codes.push(country);
  }
  const limit = 1n << BigInt(width * 8);
  let next = 0n;
  for (const line of csv.toString('utf8').trim().split(/\r?\n/)) {
    const parts = /^(\d+),(\d+),([A-Z]{2})$/.exec(line);
    if (!parts) throw new Error(`Ligne invalide : ${name}`);
    const start = BigInt(parts[1]), end = BigInt(parts[2]);
    if (start < next || end < start || end >= limit) throw new Error(`Plages incohérentes : ${name}`);
    if (next < start) range(next, '  ');
    range(start, parts[3]);
    next = end + 1n;
  }
  if (next < limit) range(next, '  ');

  // Un octet de toutes les adresses à la fois : gzip comprime mieux les longues suites de préfixes identiques.
  const count = starts.length;
  const data = Buffer.alloc(4 + width * count);
  data.writeUInt32BE(count);
  for (let i = 0; i < count; i++) {
    let address = starts[i];
    for (let j = width - 1; j >= 0; j--) {
      data[4 + j * count + i] = Number(address & 255n);
      address >>= 8n;
    }
  }
  console.log(`${name} : ${count} plages, SHA-256 ${hash}`);
  return Buffer.concat([data, Buffer.from(codes.join(''), 'ascii')]);
}

const compressed = gzipSync(Buffer.concat([table(4, 4), table(6, 16)]), { level: 9 });
const target = new URL('../../backend/src/main/resources/geo/', import.meta.url);
mkdirSync(target, { recursive: true });
writeFileSync(new URL('pays-ip.gz', target), compressed);
console.log(`pays-ip.gz : ${compressed.length} octets`);
