import * as crypto from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { CERT_YEARS, CertError, certDetails, cleanFingerprint, exportIdentity, generateIdentity, importIdentity, selfSigned } from '../src/core/certs';

// Todas las claves de estas pruebas se generan al vuelo: no hay ninguna guardada en el repositorio.
const pem = (k: crypto.KeyObject, type: 'pkcs8' | 'pkcs1' | 'sec1', passphrase?: string): string =>
  k.export({ type, format: 'pem', ...(passphrase ? { cipher: 'aes-256-cbc', passphrase } : {}) } as crypto.KeyExportOptions<'pem'>).toString();
const code = (fn: () => unknown): string => {
  try {
    fn();
    return 'sin error';
  } catch (err) {
    return err instanceof CertError ? err.code : String(err);
  }
};

describe('certificados de cliente', () => {
  it('crea un certificado propio que cualquier programa entiende', () => {
    const now = Date.UTC(2026, 11, 14, 12);
    const id = generateIdentity(now);
    const x = new crypto.X509Certificate(id.cert);
    const d = certDetails(id.cert);
    expect(d.subject).toBe('Onda IRC');
    expect(d.keyType).toBe('ECDSA P-256');
    expect(d.fingerprint).toMatch(/^[0-9a-f]{64}$/);
    // La huella es el SHA-256 del certificado tal cual viaja (DER): la que calculan Ergo, UnrealIRCd, InspIRCd…
    expect(d.fingerprint).toBe(crypto.createHash('sha256').update(x.raw).digest('hex'));
    // Y la otra, la de la clave pública (SPKI) en base64: la que UnrealIRCd llama spkifp.
    expect(d.spki).toBe(crypto.createHash('sha256').update(x.publicKey.export({ type: 'spki', format: 'der' })).digest('base64'));
    expect(d.spki).toHaveLength(44);
    // Firmado por sí mismo, con su propia clave, y válido desde ayer (por si el reloj del servidor va atrasado).
    expect(x.verify(x.publicKey)).toBe(true);
    expect(x.checkPrivateKey(crypto.createPrivateKey(id.key))).toBe(true);
    expect(x.issuer).toBe(x.subject);
    expect(Date.parse(x.validFrom)).toBeLessThan(now);
    expect(new Date(d.expires).getUTCFullYear()).toBe(2026 + CERT_YEARS);
    expect(BigInt('0x' + x.serialNumber) > 0n).toBe(true);
    expect(id.key).toContain('BEGIN PRIVATE KEY');
    // Dos certificados nunca salen iguales.
    expect(certDetails(generateIdentity(now).cert).fingerprint).not.toBe(d.fingerprint);
  });

  it('escribe bien las fechas a partir de 2050 y firma con claves RSA y Ed25519', () => {
    const rsa = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey;
    const far = new crypto.X509Certificate(selfSigned(rsa, 'Lejano', Date.UTC(2045, 0, 15)));
    expect(new Date(Date.parse(far.validTo)).getUTCFullYear()).toBe(2065);
    expect(new Date(Date.parse(far.validFrom)).getUTCFullYear()).toBe(2045);
    expect(far.verify(far.publicKey)).toBe(true);
    expect(certDetails(far.toString()).keyType).toBe('RSA 2048');
    const ed = crypto.generateKeyPairSync('ed25519').privateKey;
    const x = new crypto.X509Certificate(selfSigned(ed, 'Curva'));
    expect(x.verify(x.publicKey)).toBe(true);
    expect(certDetails(x.toString())).toMatchObject({ subject: 'Curva', keyType: 'Ed25519' });
  });

  it('importa los formatos habituales: todo en un archivo o por separado, claves antiguas y protegidas', () => {
    const rsa = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 }).privateKey;
    const ec = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).privateKey;
    const rsaCert = selfSigned(rsa, 'rsa');
    const ecCert = selfSigned(ec, 'ec');
    const fpRsa = certDetails(rsaCert).fingerprint;
    const fpEc = certDetails(ecCert).fingerprint;
    const fp = (texts: string[], pass?: string) => certDetails(importIdentity(texts, pass).cert).fingerprint;

    // Un solo archivo con el certificado y la clave, en cualquier orden y con texto alrededor (como los escribe openssl).
    expect(fp([rsaCert + pem(rsa, 'pkcs8')])).toBe(fpRsa);
    expect(fp([`Bag Attributes\n    friendlyName: yo\n${pem(ec, 'pkcs8')}\nsubject=CN = ec\n${ecCert}`])).toBe(fpEc);
    // Por separado (.crt y .key), sin importar cuál se elige primero; con finales de línea de Windows.
    expect(fp([pem(rsa, 'pkcs8'), rsaCert])).toBe(fpRsa);
    expect(fp([ecCert.replace(/\n/g, '\r\n'), pem(ec, 'pkcs8').replace(/\n/g, '\r\n')])).toBe(fpEc);
    // Claves en los formatos antiguos: «RSA PRIVATE KEY» (PKCS#1) y «EC PRIVATE KEY» (SEC1).
    expect(pem(rsa, 'pkcs1')).toContain('BEGIN RSA PRIVATE KEY');
    expect(fp([rsaCert, pem(rsa, 'pkcs1')])).toBe(fpRsa);
    expect(pem(ec, 'sec1')).toContain('BEGIN EC PRIVATE KEY');
    expect(fp([ecCert, pem(ec, 'sec1')])).toBe(fpEc);
    // Lo importado se guarda siempre igual, sea cual sea el formato de origen.
    expect(importIdentity([rsaCert, pem(rsa, 'pkcs1')]).key).toContain('BEGIN PRIVATE KEY');

    // Clave protegida con contraseña, en el formato moderno («ENCRYPTED PRIVATE KEY») y en el antiguo («Proc-Type: 4,ENCRYPTED»).
    for (const protectedKey of [pem(ec, 'pkcs8', 'secreto ñ'), pem(ec, 'sec1', 'secreto ñ'), pem(rsa, 'pkcs1', 'secreto ñ')]) {
      const cert = protectedKey.includes('RSA') ? rsaCert : ecCert;
      expect(code(() => importIdentity([cert, protectedKey]))).toBe('protegida');
      expect(code(() => importIdentity([cert, protectedKey], 'otra'))).toBe('contrasena');
      expect(fp([cert, protectedKey], 'secreto ñ')).toBe(certDetails(cert).fingerprint);
    }
    expect(pem(rsa, 'pkcs1', 'x')).toContain('Proc-Type: 4,ENCRYPTED');

    // Varios certificados (el propio y los de quien lo firmó): se queda con el que casa con la clave.
    expect(fp([ecCert + rsaCert + pem(rsa, 'pkcs8')])).toBe(fpRsa);
  });

  it('explica qué falta cuando no se puede importar', () => {
    const ec = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).privateKey;
    const other = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' }).privateKey;
    const cert = selfSigned(ec, 'yo');
    expect(code(() => importIdentity([cert]))).toBe('sin-clave');
    expect(code(() => importIdentity([pem(ec, 'pkcs8')]))).toBe('sin-certificado');
    expect(code(() => importIdentity([cert, pem(other, 'pkcs8')]))).toBe('no-coinciden');
    expect(code(() => importIdentity(['esto no es un certificado']))).toBe('formato');
    expect(code(() => importIdentity([]))).toBe('formato');
    expect(code(() => importIdentity(['-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n' + pem(ec, 'pkcs8')]))).toBe('formato');
    // Los mensajes van en español y sin tecnicismos de la biblioteca.
    try {
      importIdentity([cert]);
    } catch (err) {
      expect((err as Error).message).toMatch(/clave/i);
      expect((err as Error).message).not.toMatch(/error:|ERR_|openssl/i);
    }
  });

  it('exporta a un PEM que se puede volver a importar, con la clave cifrada si se pone contraseña', () => {
    const id = generateIdentity();
    const fp = certDetails(id.cert).fingerprint;
    const plain = exportIdentity(id);
    expect(plain).toContain('BEGIN CERTIFICATE');
    expect(plain).toContain('BEGIN PRIVATE KEY');
    expect(certDetails(importIdentity([plain]).cert).fingerprint).toBe(fp);

    const locked = exportIdentity(id, 'una clave larga con eñe');
    expect(locked).toContain('BEGIN ENCRYPTED PRIVATE KEY');
    expect(locked).not.toContain('BEGIN PRIVATE KEY');
    expect(code(() => importIdentity([locked]))).toBe('protegida');
    expect(code(() => importIdentity([locked], 'no es esta'))).toBe('contrasena');
    expect(importIdentity([locked], 'una clave larga con eñe').key).toBe(importIdentity([plain]).key);
    // Es el formato normal (PKCS#8 cifrado con PBES2): lo abre cualquiera que sepa la contraseña, no solo Onda.
    const key = /-----BEGIN ENCRYPTED PRIVATE KEY-----[\s\S]+?-----END ENCRYPTED PRIVATE KEY-----/.exec(locked)![0];
    const opened = crypto.createPrivateKey({ key, passphrase: 'una clave larga con eñe' });
    expect(new crypto.X509Certificate(id.cert).checkPrivateKey(opened)).toBe(true);
    // Cada exportación cifra con su propia sal: dos archivos del mismo certificado no son iguales.
    expect(exportIdentity(id, 'una clave larga con eñe')).not.toBe(locked);
  });

  it('limpia una huella escrita a mano', () => {
    expect(cleanFingerprint('AB:cd:01 23')).toBe('abcd0123');
    expect(cleanFingerprint('  6F6E64612D697263 \n')).toBe('6f6e64612d697263');
  });
});
