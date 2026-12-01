package pt.ul.fc.ppc.parallelbench

import org.junit.Assert.assertTrue
import org.junit.Test
import pt.ul.fc.ppc.parallelbench.core.RawTestCodec
import pt.ul.fc.ppc.parallelbench.core.SelfCheck
import java.nio.file.Files

/** Corre o self-check na JVM do computador (Run 'SelfCheckTest' no Android Studio, ou ./gradlew test). */
class SelfCheckTest {
    @Test
    fun allApproachesMatchSequentialReference() {
        val dir = Files.createTempDirectory("pbench").toFile()
        val ok = SelfCheck.run(dir, RawTestCodec) { println(it) }
        dir.deleteRecursively()
        assertTrue("self-check falhou (ver output)", ok)
    }
}
