import * as fs from 'node:fs';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';
import { NETWORK_CATALOG } from '../src/core/network-catalog';

/**
 * La app de Android lleva una copia reducida del catálogo de redes (un servidor por red, el cifrado si
 * lo hay). Esta prueba comprueba que la copia está al día. Para regenerarla tras tocar el catálogo:
 *
 *   ONDA_EXPORTAR=1 npx vitest run test/android-catalog.test.ts
 */
const FILE = path.join(__dirname, '..', 'android', 'core', 'src', 'main', 'resources', 'onda', 'redes.json');

function androidCatalog(): string {
  const items = NETWORK_CATALOG.map((n) => {
    const s = n.servers.find((x) => x.tls) ?? n.servers[0];
    return {
      name: n.name,
      lang: n.lang,
      users: n.users ?? 0,
      ...(n.category ? { category: n.category } : {}),
      host: s.host,
      port: s.port,
      tls: s.tls,
    };
  });
  return `[\n${items.map((i) => JSON.stringify(i)).join(',\n')}\n]\n`;
}

describe('catálogo de redes para Android', () => {
  it('la copia de android/ coincide con el catálogo del escritorio', () => {
    const expected = androidCatalog();
    if (process.env.ONDA_EXPORTAR) fs.writeFileSync(FILE, expected);
    const actual = fs.existsSync(FILE) ? fs.readFileSync(FILE, 'utf8') : '';
    expect(actual === expected, 'android/core/src/main/resources/onda/redes.json no está al día: ejecuta ONDA_EXPORTAR=1 npx vitest run test/android-catalog.test.ts').toBe(true);
  });
});
