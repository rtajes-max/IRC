/**
 * Certificados de cliente. Con uno, el servidor te reconoce por la propia conexión cifrada, sin contraseña: así
 * se identifican los operadores de red (su bloque de operador lleva la huella del certificado) y también se
 * puede iniciar sesión en una cuenta (SASL EXTERNAL).
 *
 * Aquí se crean (autofirmados, que es lo habitual en IRC: el servidor solo mira la huella), se leen de un
 * archivo PEM —el formato de mIRC, HexChat, irssi y de las guías de las redes— y se vuelven a escribir.
 */
import * as crypto from 'node:crypto';

/** Un certificado con su clave privada. */
export interface Identity {
  /** El certificado en PEM (y detrás, si los trae, los intermedios que lo acompañan). */
  cert: string;
  /** La clave privada en PEM (PKCS#8, sin cifrar). */
  key: string;
}

/** Lo que se puede enseñar de un certificado. */
export interface CertDetails {
  /** Huella SHA-256 en hexadecimal y minúsculas, sin separadores: lo que se le da a quien administra el servidor. */
  fingerprint: string;
  /**
   * Huella de la clave pública (SHA-256 de su SPKI, en base64). Algunos servidores la admiten en lugar de la
   * anterior (UnrealIRCd la llama `spkifp`): no cambia si el certificado se renueva con la misma clave.
   */
  spki: string;
  /** Nombre que lleva dentro (CN). */
  subject: string;
  /** Cuándo caduca (ms). */
  expires: number;
  /** «ECDSA P-256», «RSA 2048», «Ed25519»… */
  keyType: string;
}

export type CertErrorCode =
  /** El archivo no trae ningún certificado. */
  | 'sin-certificado'
  /** Trae el certificado pero no su clave privada. */
  | 'sin-clave'
  /** La clave está protegida y hace falta su contraseña. */
  | 'protegida'
  /** La contraseña de la clave no es esa. */
  | 'contrasena'
  /** La clave no es la de ese certificado. */
  | 'no-coinciden'
  /** No es un PEM, o es un tipo de clave que no sirve para conectar. */
  | 'formato';

export class CertError extends Error {
  constructor(public code: CertErrorCode, message: string) {
    super(message);
    this.name = 'CertError';
  }
}

// ---------------------------------------------------------------- DER

/** Un elemento DER: etiqueta, longitud y contenido. */
function tlv(tag: number, content: Buffer): Buffer {
  const n = content.length;
  let head: number[];
  if (n < 0x80) head = [tag, n];
  else if (n < 0x100) head = [tag, 0x81, n];
  else if (n < 0x10000) head = [tag, 0x82, n >> 8, n & 0xff];
  else head = [tag, 0x83, n >> 16, (n >> 8) & 0xff, n & 0xff];
  return Buffer.concat([Buffer.from(head), content]);
}
const seq = (...items: Buffer[]) => tlv(0x30, Buffer.concat(items));
const set = (...items: Buffer[]) => tlv(0x31, Buffer.concat(items));
const octets = (b: Buffer) => tlv(0x04, b);
const utf8 = (s: string) => tlv(0x0c, Buffer.from(s, 'utf8'));
const bits = (b: Buffer) => tlv(0x03, Buffer.concat([Buffer.from([0]), b]));
const NULL = Buffer.from([0x05, 0x00]);

/** Entero positivo a partir de sus bytes (se quitan los ceros de delante y se evita que parezca negativo). */
function int(value: Buffer | number): Buffer {
  let b: Buffer;
  if (typeof value === 'number') {
    const hex = value.toString(16);
    b = Buffer.from(hex.length % 2 ? '0' + hex : hex, 'hex');
  } else b = value;
  let i = 0;
  while (i < b.length - 1 && b[i] === 0) i++;
  b = b.subarray(i);
  if (b[0] & 0x80) b = Buffer.concat([Buffer.from([0]), b]);
  return tlv(0x02, b);
}

function oid(dotted: string): Buffer {
  const arcs = dotted.split('.').map(Number);
  const out = [arcs[0] * 40 + arcs[1]];
  for (const arc of arcs.slice(2)) {
    const chunk = [arc & 0x7f];
    for (let v = Math.floor(arc / 128); v > 0; v = Math.floor(v / 128)) chunk.unshift((v & 0x7f) | 0x80);
    out.push(...chunk);
  }
  return tlv(0x06, Buffer.from(out));
}

/** Fecha en el formato de los certificados: UTCTime hasta 2049 y GeneralizedTime desde 2050 (RFC 5280). */
function time(ms: number): Buffer {
  const d = new Date(ms);
  const p = (v: number) => String(v).padStart(2, '0');
  const rest = `${p(d.getUTCMonth() + 1)}${p(d.getUTCDate())}${p(d.getUTCHours())}${p(d.getUTCMinutes())}${p(d.getUTCSeconds())}Z`;
  const year = d.getUTCFullYear();
  return year < 2050 ? tlv(0x17, Buffer.from(p(year % 100) + rest, 'latin1')) : tlv(0x18, Buffer.from(String(year) + rest, 'latin1'));
}

function toPem(label: string, der: Buffer): string {
  const b64 = der.toString('base64').replace(/(.{64})/g, '$1\n').trimEnd();
  return `-----BEGIN ${label}-----\n${b64}\n-----END ${label}-----\n`;
}

// ---------------------------------------------------------------- crear

const OID = {
  commonName: '2.5.4.3',
  ecdsaSha256: '1.2.840.10045.4.3.2',
  rsaSha256: '1.2.840.113549.1.1.11',
  ed25519: '1.3.101.112',
  pbes2: '1.2.840.113549.1.5.13',
  pbkdf2: '1.2.840.113549.1.5.12',
  hmacSha256: '1.2.840.113549.2.9',
  aes256cbc: '2.16.840.1.101.3.4.1.42',
};

/** Años que vale un certificado recién creado. Largo a propósito: nadie se acuerda de renovarlo. */
export const CERT_YEARS = 20;

/**
 * Certificado autofirmado para una clave. El algoritmo de firma sale del tipo de clave (ECDSA, RSA o Ed25519).
 * No lleva extensiones: los servidores de IRC solo calculan su huella.
 */
export function selfSigned(privateKey: crypto.KeyObject, name: string, now = Date.now()): string {
  const type = privateKey.asymmetricKeyType;
  const algorithm =
    type === 'ec' ? seq(oid(OID.ecdsaSha256))
    : type === 'rsa' ? seq(oid(OID.rsaSha256), NULL)
    : type === 'ed25519' ? seq(oid(OID.ed25519))
    : null;
  if (!algorithm) throw new CertError('formato', 'Ese tipo de clave no sirve para un certificado de cliente.');
  const spki = crypto.createPublicKey(privateKey).export({ type: 'spki', format: 'der' });
  const serial = crypto.randomBytes(16);
  serial[0] = (serial[0] & 0x7f) || 1;
  // Un día de margen hacia atrás por si el reloj del servidor va retrasado.
  const from = new Date(now - 86_400_000);
  const to = new Date(from);
  to.setUTCFullYear(to.getUTCFullYear() + CERT_YEARS);
  const who = seq(set(seq(oid(OID.commonName), utf8(name))));
  const tbs = seq(tlv(0xa0, int(2)), int(serial), algorithm, who, seq(time(from.getTime()), time(to.getTime())), who, spki);
  const signature = crypto.sign(type === 'ed25519' ? null : 'sha256', tbs, privateKey);
  return toPem('CERTIFICATE', seq(tbs, algorithm, bits(signature)));
}

/** Crea un certificado nuevo con su clave (ECDSA P-256: pequeña, rápida y admitida en todas partes). */
export function generateIdentity(now = Date.now()): Identity {
  const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  return { cert: selfSigned(privateKey, 'Onda IRC', now), key: privateKey.export({ type: 'pkcs8', format: 'pem' }) as string };
}

// ---------------------------------------------------------------- leer

interface PemBlock {
  label: string;
  /** El bloque entero, de BEGIN a END. */
  pem: string;
  /** Lleva las cabeceras del cifrado antiguo de OpenSSL («Proc-Type: 4,ENCRYPTED»). */
  legacyEncrypted: boolean;
}

function pemBlocks(text: string): PemBlock[] {
  const out: PemBlock[] = [];
  const re = /-----BEGIN ([A-Z0-9 ]+)-----([\s\S]*?)-----END \1-----/g;
  for (let m = re.exec(text); m; m = re.exec(text)) {
    out.push({ label: m[1], pem: m[0] + '\n', legacyEncrypted: /Proc-Type:\s*4,\s*ENCRYPTED/i.test(m[2]) });
  }
  return out;
}

const KEY_TYPES = new Set(['ec', 'rsa', 'rsa-pss', 'ed25519', 'ed448']);

/**
 * Lee un certificado y su clave de uno o varios archivos PEM (juntos en uno, como los de mIRC o HexChat, o por
 * separado: «.crt» y «.key»). Lo devuelve ya comprobado y con la clave sin cifrar.
 */
export function importIdentity(texts: string[], passphrase?: string): Identity {
  const blocks = texts.flatMap(pemBlocks);
  const certs = blocks.filter((b) => /^(X509 |TRUSTED )?CERTIFICATE$/.test(b.label));
  const keys = blocks.filter((b) => b.label.endsWith('PRIVATE KEY'));
  if (!certs.length && !keys.length) {
    throw new CertError('formato', 'Ese archivo no es un certificado en formato PEM (los que empiezan por «-----BEGIN CERTIFICATE-----»).');
  }
  if (!certs.length) throw new CertError('sin-certificado', 'Ahí está la clave privada, pero falta el certificado. Elige también su archivo (.crt, .cer o .pem).');
  if (!keys.length) throw new CertError('sin-clave', 'Ahí está el certificado, pero falta su clave privada. Elige también su archivo (.key o .pem).');

  const kb = keys[0];
  const encrypted = kb.label === 'ENCRYPTED PRIVATE KEY' || kb.legacyEncrypted;
  if (encrypted && !passphrase) throw new CertError('protegida', 'La clave privada está protegida con contraseña.');
  let key: crypto.KeyObject;
  try {
    key = crypto.createPrivateKey({ key: kb.pem, format: 'pem', passphrase: encrypted ? passphrase : undefined });
  } catch {
    if (encrypted) throw new CertError('contrasena', 'Esa no es la contraseña de la clave privada.');
    throw new CertError('formato', 'No se ha podido leer la clave privada: el archivo está dañado o no es una clave.');
  }
  if (!KEY_TYPES.has(key.asymmetricKeyType ?? '')) throw new CertError('formato', 'Ese tipo de clave no sirve para conectar.');

  // El certificado que corresponde a la clave va el primero; el resto (intermedios), detrás y en su orden.
  const parsed: { x: crypto.X509Certificate; mine: boolean }[] = [];
  for (const c of certs) {
    try {
      const x = new crypto.X509Certificate(c.pem);
      parsed.push({ x, mine: x.checkPrivateKey(key) });
    } catch {
      /* un bloque ilegible no impide usar los demás */
    }
  }
  const own = parsed.find((p) => p.mine);
  if (!own) {
    throw new CertError(
      parsed.length ? 'no-coinciden' : 'formato',
      parsed.length ? 'La clave privada no es la de ese certificado.' : 'No se ha podido leer el certificado: el archivo está dañado.',
    );
  }
  const chain = [own, ...parsed.filter((p) => p !== own)].map((p) => p.x.toString().trimEnd() + '\n').join('');
  return { cert: chain, key: key.export({ type: 'pkcs8', format: 'pem' }) as string };
}

function keyLabel(k: crypto.KeyObject): string {
  const d = k.asymmetricKeyDetails ?? {};
  switch (k.asymmetricKeyType) {
    case 'ec':
      return `ECDSA ${({ prime256v1: 'P-256', secp384r1: 'P-384', secp521r1: 'P-521' } as Record<string, string>)[d.namedCurve ?? ''] ?? d.namedCurve ?? ''}`.trim();
    case 'rsa':
    case 'rsa-pss':
      return `RSA ${d.modulusLength ?? ''}`.trim();
    case 'ed25519':
      return 'Ed25519';
    case 'ed448':
      return 'Ed448';
    default:
      return k.asymmetricKeyType ?? '';
  }
}

/** Huella, nombre, caducidad y tipo de clave del certificado (el primero, si el PEM trae varios). */
export function certDetails(certPem: string): CertDetails {
  const x = new crypto.X509Certificate(certPem);
  const cn = /(?:^|\n)CN=([^\n]*)/.exec(x.subject)?.[1];
  return {
    fingerprint: x.fingerprint256.replace(/:/g, '').toLowerCase(),
    spki: crypto.createHash('sha256').update(x.publicKey.export({ type: 'spki', format: 'der' })).digest('base64'),
    subject: cn ?? x.subject.split('\n')[0] ?? '',
    expires: Date.parse(x.validTo),
    keyType: keyLabel(x.publicKey),
  };
}

/** Deja una huella escrita a mano (con dos puntos, espacios o mayúsculas) como la escribe Onda. */
export function cleanFingerprint(fp: string): string {
  return fp.replace(/[^0-9a-f]/gi, '').toLowerCase();
}

// ---------------------------------------------------------------- escribir

/** Vueltas de PBKDF2 al proteger con contraseña un certificado exportado. */
export const EXPORT_ROUNDS = 200_000;

/**
 * El certificado y su clave en un solo PEM, para llevarlo a otro equipo o a otro programa. Con contraseña, la
 * clave va cifrada (PKCS#8 con PBES2: PBKDF2-HMAC-SHA256 y AES-256-CBC, que es lo que entiende cualquier
 * OpenSSL moderno); sin ella, en claro, y quien tenga el archivo puede hacerse pasar por ti.
 */
export function exportIdentity(id: Identity, passphrase?: string): string {
  let keyPem = id.key.trimEnd() + '\n';
  if (passphrase) {
    const plain = crypto.createPrivateKey(id.key).export({ type: 'pkcs8', format: 'der' });
    const salt = crypto.randomBytes(16);
    const iv = crypto.randomBytes(16);
    const derived = crypto.pbkdf2Sync(Buffer.from(passphrase, 'utf8'), salt, EXPORT_ROUNDS, 32, 'sha256');
    const cipher = crypto.createCipheriv('aes-256-cbc', derived, iv);
    const data = Buffer.concat([cipher.update(plain), cipher.final()]);
    const kdf = seq(oid(OID.pbkdf2), seq(octets(salt), int(EXPORT_ROUNDS), seq(oid(OID.hmacSha256), NULL)));
    const scheme = seq(oid(OID.aes256cbc), octets(iv));
    keyPem = toPem('ENCRYPTED PRIVATE KEY', seq(seq(oid(OID.pbes2), seq(kdf, scheme)), octets(data)));
  }
  return id.cert.trimEnd() + '\n' + keyPem;
}
