package es.rogertp.onda.service

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import es.rogertp.onda.core.cert.SecretBox
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Cifra las contraseñas y las claves de los certificados con una clave que vive en el almacén de claves de
 * Android y no sale de él: quien se lleve los archivos de la app no puede leerlos en otro sitio.
 *
 * Si el almacén falla (pasa en algún móvil), [seal] devuelve null y el dato se guarda como hasta ahora, en el
 * espacio privado de la app; y lo que no se pueda abrir se trata como perdido, sin romper nada.
 */
class KeystoreBox(private val alias: String = ALIAS) : SecretBox {
    private var cached: SecretKey? = null

    // Sincronizado: dos hilos creando la clave a la vez dejarían ilegible lo cifrado con la primera.
    @Synchronized
    private fun key(create: Boolean): SecretKey? {
        cached?.let { return it }
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val found = store.getKey(alias, null) as? SecretKey ?: if (create) newKey() else null
        cached = found
        return found
    }

    private fun newKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec) }.generateKey()
    }

    override fun seal(plain: String): String? = try {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        // El vector de inicio lo elige el almacén (uno nuevo cada vez): se guarda delante de lo cifrado.
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        Base64.encodeToString(byteArrayOf(iv.size.toByte()) + iv + body, Base64.NO_WRAP)
    } catch (e: Exception) {
        null
    }

    override fun open(sealed: String): String? = try {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val ivSize = raw[0].toInt()
        val key = key(create = false)
        if (key == null || ivSize <= 0 || raw.size < 1 + ivSize + TAG_BITS / 8) {
            null
        } else {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, raw, 1, ivSize))
            String(cipher.doFinal(raw, 1 + ivSize, raw.size - 1 - ivSize), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "onda-secretos"
        const val CIPHER = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
    }
}
