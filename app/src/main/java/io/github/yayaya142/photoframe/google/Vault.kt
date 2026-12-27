package io.github.yayaya142.photoframe.google

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface Vault {
    fun lock(text: String): String
    /** Null when it cannot be read any more; the user then signs in again. */
    fun open(locked: String): String?
}

/** AES-GCM with a key that Android's keystore never lets out, so a copy of the app's files is useless elsewhere. */
object KeystoreVault : Vault {
    private const val NAME = "google_account"
    private const val IV = 12

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(NAME, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build(),
            )
            generateKey()
        }
    }

    private fun cipher() = Cipher.getInstance("AES/GCM/NoPadding")

    override fun lock(text: String): String {
        val c = cipher().apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    override fun open(locked: String): String? = try {
        val all = Base64.decode(locked, Base64.NO_WRAP)
        val c = cipher().apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, IV)) }
        String(c.doFinal(all, IV, all.size - IV))
    } catch (_: GeneralSecurityException) { null } catch (_: IllegalArgumentException) { null }
}
