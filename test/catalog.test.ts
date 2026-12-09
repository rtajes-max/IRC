import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { describe, expect, it } from 'vitest';
import { AppCore } from '../src/core/app';
import { NETWORK_CATALOG } from '../src/core/network-catalog';

describe('catálogo de redes', () => {
  it('cada red tiene nombre único, servidores válidos y viene ordenada por usuarios', () => {
    const names = NETWORK_CATALOG.map((n) => n.name.toLowerCase());
    expect(new Set(names).size).toBe(names.length);
    expect(NETWORK_CATALOG.length).toBeGreaterThan(100);
    for (const n of NETWORK_CATALOG) {
      expect(n.servers.length).toBeGreaterThan(0);
      for (const s of n.servers) {
        expect(s.host).toMatch(/^([a-z0-9-]+\.)+[a-z]{2,}$/i);
        expect(s.port).toBeGreaterThan(0);
        expect(s.port).toBeLessThan(65536);
      }
      if (n.website) expect(n.website).toMatch(/^https?:\/\//);
      if (n.category) expect(['adultos', 'descargas']).toContain(n.category);
    }
    const users = NETWORK_CATALOG.map((n) => n.users ?? 0).filter(Boolean);
    expect([...users].sort((a, b) => b - a)).toEqual(users);
    expect(NETWORK_CATALOG.filter((n) => n.category).map((n) => n.name)).toContain('P2P-NET');
    expect(NETWORK_CATALOG.find((n) => n.name === 'Libera.Chat')?.servers[0]).toMatchObject({ host: 'irc.libera.chat', port: 6697, tls: true });
  });

  it('/server con el nombre de una red del catálogo conecta a su servidor cifrado', () => {
    const app = new AppCore({ dataDir: fs.mkdtempSync(path.join(os.tmpdir(), 'onda-cat-')) });
    app.on('ui', () => undefined);
    app.input('local', '*', '/server liberachat');
    app.input('local', '*', '/server Undernet');
    app.input('local', '*', '/server irc.libera.chat');
    const cfgs = [...app.sessions.values()].map((s) => {
      s.client.on('error', () => undefined);
      return `${s.cfg.name}|${s.cfg.host}:${s.cfg.port}|${s.cfg.tls}`;
    });
    expect(cfgs).toEqual([
      'Libera.Chat|irc.libera.chat:6697|true',
      'Undernet|irc.undernet.org:6667|false',
      'irc.libera.chat|irc.libera.chat:6667|false',
    ]);
    for (const s of [...app.sessions.keys()]) app.closeSession(s);
    app.shutdown();
  });
});
