package li.gkd.app.network

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import li.gkd.app.app

actual object GithubAppTokenStore {
    private const val KEY_ALIAS = "gkd.github.app.oauth.v1"
    private const val TOKEN_FILE = "github_app_token.enc"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128

    actual suspend fun load(): GithubUserToken? = withContext(Dispatchers.IO) {
        val file = tokenFile()
        if (!file.isFile) return@withContext null
        val encrypted = file.readBytes()
        require(encrypted.size > IV_LENGTH + 16) { "Stored GitHub token is damaged" }
        val iv = encrypted.copyOfRange(0, IV_LENGTH)
        val ciphertext = encrypted.copyOfRange(IV_LENGTH, encrypted.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        decode(cipher.doFinal(ciphertext).decodeToString())
    }

    actual suspend fun save(token: GithubUserToken) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val ciphertext = cipher.doFinal(encode(token).encodeToByteArray())
        val bytes = ByteBuffer.allocate(cipher.iv.size + ciphertext.size)
            .put(cipher.iv)
            .put(ciphertext)
            .array()
        val target = tokenFile()
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        try {
            temporary.writeBytes(bytes)
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            temporary.delete()
        }
        Unit
    }

    actual suspend fun clear() = withContext(Dispatchers.IO) {
        tokenFile().delete()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (store.containsAlias(KEY_ALIAS)) store.deleteEntry(KEY_ALIAS)
        Unit
    }

    private fun tokenFile(): File = app.noBackupFilesDir.resolve(TOKEN_FILE)

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encode(token: GithubUserToken): String = listOf(
        token.accessToken,
        token.accessTokenExpiresInSeconds?.toString().orEmpty(),
        token.refreshToken.orEmpty(),
        token.refreshTokenExpiresInSeconds?.toString().orEmpty(),
        token.tokenType,
    ).joinToString("\n")

    private fun decode(value: String): GithubUserToken {
        val fields = value.split('\n')
        require(fields.size == 5 && fields[0].isNotBlank()) { "Stored GitHub token is invalid" }
        return GithubUserToken(
            accessToken = fields[0],
            accessTokenExpiresInSeconds = fields[1].toIntOrNull(),
            refreshToken = fields[2].ifBlank { null },
            refreshTokenExpiresInSeconds = fields[3].toIntOrNull(),
            tokenType = fields[4].ifBlank { "bearer" },
        )
    }
}
