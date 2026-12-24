package eu.streamx.app

import org.bouncycastle.crypto.CryptoException
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

/**
 * Échange de clé du transfert entre télés : J-PAKE (RFC 8236, implémentation BouncyCastle), authentifié par le code à 6 chiffres.
 *
 * Avec une clé simplement dérivée du code, il suffisait d'enregistrer un envoi puis d'essayer le million de codes chez soi.
 * Ici, ce qui circule ne permet de vérifier aucun code hors ligne : chaque essai exige un échange en direct avec la télé,
 * qui se verrouille après quelques erreurs. La source ne chiffre ses données qu'après avoir vérifié que l'autre côté connaît le code.
 *
 * Ordre : la source envoie [round1] ; la destination répond [round1] + [round2] ; la source envoie [round2] + [proof] ;
 * la destination vérifie puis répond [proof] ; la source vérifie. De chaque côté, [proof] s'appelle avant [acceptProof].
 * Un objet ne sert qu'à un seul échange.
 * Toute donnée invalide ou un code différent lève [CryptoException].
 */
internal class TransferPake(source: Boolean, code: String) {
    private val me = if (source) SOURCE else DEST
    private val peer = if (source) DEST else SOURCE
    private val p = JPAKEParticipant(me, code.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072, SHA256Digest(), SecureRandom())
    private var material: BigInteger? = null
    private var verified = false

    fun round1(): String = p.createRound1PayloadToSend().let {
        pack(listOf(it.gx1, it.gx2) + it.knowledgeProofForX1 + it.knowledgeProofForX2)
    }

    fun acceptRound1(s: String) {
        val v = unpack(s, 6)
        p.validateRound1PayloadReceived(JPAKERound1Payload(peer, v[0], v[1], arrayOf(v[2], v[3]), arrayOf(v[4], v[5])))
    }

    fun round2(): String = p.createRound2PayloadToSend().let { pack(listOf(it.a) + it.knowledgeProofForX2s) }

    fun acceptRound2(s: String) {
        val v = unpack(s, 3)
        p.validateRound2PayloadReceived(JPAKERound2Payload(peer, v[0], arrayOf(v[1], v[2])))
        material = p.calculateKeyingMaterial()
    }

    /** Preuve que ce côté a obtenu la même clé, donc connaît le code. */
    fun proof(): String = pack(listOf(p.createRound3PayloadToSend(checkNotNull(material)).macTag.mod(TAG_MOD)))

    fun acceptProof(s: String) {
        val t = unpack(s, 1)[0]
        if (t >= TAG_MOD) throw CryptoException("taille")
        // BouncyCastle lit l'empreinte (256 bits) comme un nombre signé : on lui rend son signe.
        val tag = if (t.testBit(255)) t - TAG_MOD else t
        p.validateRound3PayloadReceived(JPAKERound3Payload(peer, tag), checkNotNull(material))
        verified = true
    }

    /** Clé AES-256 commune ; refusée tant que l'autre côté n'a pas prouvé qu'il connaît le code. */
    fun key(): SecretKeySpec {
        check(verified)
        val md = MessageDigest.getInstance("SHA-256")
        md.update("streamx-transfer-v2|aes".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(md.digest(checkNotNull(material).toByteArray()), "AES")
    }

    companion object {
        private const val SOURCE = "streamx-source"
        private const val DEST = "streamx-destination"
        private val TAG_MOD = BigInteger.ONE.shiftLeft(256)
        /** Nombres d'au plus 3072 bits, en hexadécimal, séparés par des points. */
        private val HEX = Regex("[0-9a-f]{1,768}")

        private fun pack(v: List<BigInteger>): String = v.joinToString(".") { it.toString(16) }

        private fun unpack(s: String, n: Int): List<BigInteger> {
            if (s.length > n * 769) throw CryptoException("taille")
            val parts = s.split('.')
            if (parts.size != n || parts.any { !HEX.matches(it) }) throw CryptoException("format")
            return parts.map { BigInteger(it, 16) }
        }
    }
}
