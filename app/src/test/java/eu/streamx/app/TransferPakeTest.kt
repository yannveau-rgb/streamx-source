package eu.streamx.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferPakeTest {
    private class Run(val src: TransferPake, val dst: TransferPake, val wire: List<String>)

    /** Même ordre d'appels que TransferClient.send et TransferServer. */
    private fun exchange(srcCode: String, dstCode: String): Run {
        val src = TransferPake(source = true, code = srcCode)
        val dst = TransferPake(source = false, code = dstCode)
        val s1 = src.round1()
        val d1 = dst.round1()
        dst.acceptRound1(s1)
        val d2 = dst.round2()
        src.acceptRound1(d1)
        val s2 = src.round2()
        src.acceptRound2(d2)
        val s3 = src.proof()
        dst.acceptRound2(s2)
        val d3 = dst.proof()
        dst.acceptProof(s3)
        src.acceptProof(d3)
        return Run(src, dst, listOf(s1, d1, d2, s2, s3, d3))
    }

    @Test fun memeCodeDonneLaMemeCle() {
        val r = exchange("042917", "042917")
        assertTrue(r.src.key().encoded.size == 32)
        assertArrayEquals(r.src.key().encoded, r.dst.key().encoded)
    }

    /** L'empreinte est un nombre signé : sans précaution, un échange sur deux échouait. */
    @Test fun echangeFiableSurPlusieursEssais() {
        repeat(20) { exchange("271828", "271828") }
    }

    @Test fun chaqueEchangeAUneCleDifferente() {
        assertFalse(exchange("123456", "123456").src.key().encoded.contentEquals(exchange("123456", "123456").src.key().encoded))
    }

    @Test fun mauvaisCodeRefuse() {
        assertThrows(Exception::class.java) { exchange("123456", "123457") }
    }

    @Test fun pasDeCleSansPreuveDeLAutreCote() {
        val src = TransferPake(source = true, code = "123456")
        val dst = TransferPake(source = false, code = "654321")
        val s1 = src.round1(); val d1 = dst.round1()
        dst.acceptRound1(s1); src.acceptRound1(d1)
        val d2 = dst.round2(); src.round2()
        src.acceptRound2(d2)
        src.proof()
        assertThrows(IllegalStateException::class.java) { src.key() }
    }

    /** Une fausse télé qui renvoie à la source ses propres messages n'obtient rien. */
    @Test fun messagesRenvoyesRefuses() {
        val src = TransferPake(source = true, code = "123456")
        val s1 = src.round1()
        assertThrows(Exception::class.java) { src.acceptRound1(s1) }
    }

    @Test fun messagesMalFormesRefuses() {
        for (bad in listOf("", "1.2", "zz.1.1.1.1.1", "0.0.0.0.0.0", "1.1.1.1.1.1", "-1.1.1.1.1.1", "f".repeat(20_000))) {
            val dst = TransferPake(source = false, code = "123456")
            dst.round1()
            assertThrows(bad.take(12), Exception::class.java) { dst.acceptRound1(bad) }
        }
    }

    @Test fun tailleDesMessagesSousLaLimiteDuServeur() {
        assertTrue(exchange("000000", "000000").wire.all { it.length < 8 * 1024 })
    }
}
