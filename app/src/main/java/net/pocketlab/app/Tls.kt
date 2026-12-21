package net.pocketlab.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory
import javax.security.auth.x500.X500Principal

/**
 * Panel için isteğe bağlı HTTPS (deneysel). Özel anahtar AndroidKeyStore içinde üretilir ve dışarı çıkmaz;
 * sertifika kendinden imzalıdır. Tarayıcı ilk bağlanışta uyarı gösterir: Ayarlar'daki SHA-256 parmak iziyle
 * karşılaştırıp onaylamak "ilk kullanımda güven" modelidir (CA tarafından doğrulanmış sertifika değildir).
 */
object Tls {
    private const val ALIAS = "pocketlab_panel_tls"

    private fun store(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized private fun ensureKey(ks: KeyStore) {
        if (ks.containsAlias(ALIAS)) return
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=PocketLab"))
            .setCertificateNotBefore(Date(System.currentTimeMillis() - 24L * 3600 * 1000))
            .setCertificateNotAfter(Date(System.currentTimeMillis() + 3650L * 24 * 3600 * 1000))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
    }

    fun factory(): SSLServerSocketFactory {
        val ks = store(); ensureKey(ks)
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, null) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }.serverSocketFactory
    }

    /** Sertifikanın SHA-256 parmak izi (AA:BB:... biçimi); kullanıcı tarayıcıdaki ile karşılaştırır. */
    fun fingerprint(): String {
        val ks = store(); ensureKey(ks)
        val der = ks.getCertificate(ALIAS).encoded
        return MessageDigest.getInstance("SHA-256").digest(der).joinToString(":") { "%02X".format(it) }
    }
}
