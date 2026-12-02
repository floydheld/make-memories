package io.github.floydheld.makememories

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import java.security.SecureRandom

// Encrypts passwords in the settings with an AES key kept in the Android Keystore. The key can't be read out of the
// device and needs no unlock. It is not part of backups: a settings file carries them sealed with a password of its own instead (see seal).
object Secret {
    private const val ALIAS = "settings"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    fun encrypt(text: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    // Text sealed with a password, for a settings file that can go to another phone: AES-GCM with a key made from the password with
    // PBKDF2 (a new salt each time), all base64. Takes a moment, on purpose.
    fun seal(text: String, password: String): JSONObject {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, keyFrom(password, salt))
        val b64 = { b: ByteArray -> Base64.encodeToString(b, Base64.NO_WRAP) }
        return JSONObject().put("kdf", "PBKDF2WithHmacSHA256").put("iterations", ITERATIONS).put("salt", b64(salt)).put("iv", b64(c.iv)).put("data", b64(c.doFinal(text.toByteArray())))
    }

    // what seal sealed, or null with the wrong password
    fun open(sealed: JSONObject, password: String): String? = runCatching {
        val b = { k: String -> Base64.decode(sealed.getString(k), Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, keyFrom(password, b("salt"), sealed.optInt("iterations", ITERATIONS)), GCMParameterSpec(128, b("iv")))
        String(c.doFinal(b("data")))
    }.getOrNull()

    private const val ITERATIONS = 300_000

    private fun keyFrom(password: String, salt: ByteArray, iterations: Int = ITERATIONS): SecretKey =
        SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256)).encoded, "AES")

    // null when it can't be decrypted, e.g. after restoring a backup on another phone
    fun decrypt(data: String): String? = runCatching {
        val b = Base64.decode(data, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrNull()
}
