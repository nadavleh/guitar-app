package app.guitar.theory

import app.guitar.theory.UserDataBundle.Decoded
import app.guitar.theory.UserDataBundle.ScoreRow
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Review E7: the one export/import file of all user data. Reads the SAME fixture as the
 * web twin's check (chorect-web/test/verify/userdata.ts), so a file written by one
 * platform imports on the other.
 */
@Tag("theory-core")
class UserDataBundleTest {

    private val fixture: String =
        java.io.File("../tools/fixtures/user-data-v1.json").readText(Charsets.UTF_8).replace("\r\n", "\n").trimEnd()

    private fun ok(text: String) = assertIs<Decoded.Ok>(UserDataBundle.decode(text)).data

    @Test
    fun `fixture decodes into every section`() {
        val d = ok(fixture)
        assertEquals("2026-12-10T09:00:00.000Z", d.exportedAt)
        assertEquals(listOf(38, 45, 50, 54, 57, 62), d.customTunings["Open D"])
        assertEquals(setOf("Samba groove", "Partido"), d.savedBeats.keys)
        assertEquals("Intro=surdo:Marcação,Marcação", d.drumBlocks["Intro"])
        assertEquals("My surdo=surdo:0:1,-,-,-", d.userPhrases["My surdo"])
        assertEquals(mapOf("surdo" to 0.85, "tamborim:1" to 0.5, "~master" to 1.0), d.drumVolumes)
        assertEquals(listOf(ScoreRow(14, 16, 61234, 1765000000000, "progression"),
            ScoreRow(9, 10, 30500, 1765000500000, "intervals")), d.challengeScores)
        assertEquals(mapOf("I-vi-ii-V" to 3, "ii-V-I" to 1), d.progressionMistakes)
        assertEquals("0:48.52.55,45.48.52", d.progressionMistakeTakes["I-vi-ii-V"])
        assertEquals(2, IntervalMisses.decode(d.intervalMisses).size)
        assertEquals("teal", d.settings["accent"])
    }

    @Test
    fun `round trip reproduces the fixture byte for byte`() {
        val once = UserDataBundle.encode(ok(fixture))
        assertEquals(fixture, once)
        assertEquals(ok(fixture), ok(once))
    }

    @Test
    fun `malformed entries are kept, not dropped, and not imported`() {
        val d = ok(fixture)
        assertEquals("E,A,D", d.kept["customTunings"]?.get("Bad tuning"))
        assertTrue("Bad, name" in d.kept["savedBeats"].orEmpty())
        assertTrue("Mismatch" in d.kept["drumBlocks"].orEmpty())
        assertEquals(1.5, d.kept["drumVolumes"]?.get("loud"))
        assertEquals(1, d.keptScores.size)
        assertEquals(5, d.skipped)
        val again = UserDataBundle.encode(d)
        assertTrue("\"Bad tuning\": \"E,A,D\"" in again && "\"loud\": 1.5" in again)
    }

    @Test
    fun `unknown keys are carried through`() {
        val d = ok(fixture)
        assertEquals(true, d.settings["futureSetting"])
        assertEquals(mapOf("x" to 1.0), d.extraData["futureSection"])
        assertTrue(d.extra.containsKey("note"))
    }

    @Test
    fun `summary names every imported kind and the skipped count`() {
        assertEquals(
            "2 beats, 1 block, 1 phrase, 1 tuning, 2 scores, 2 drill items, 1 drill take, " +
                "2 interval misses, 3 mixer levels, settings imported (5 unreadable entries skipped)",
            UserDataBundle.summary(ok(fixture)))
        assertEquals("Nothing imported", UserDataBundle.summary(UserDataBundle.UserData()))
    }

    @Test
    fun `newer versions and foreign files are rejected with a message`() {
        val newer = assertIs<Decoded.Error>(UserDataBundle.decode(fixture.replace("\"version\": 1", "\"version\": 2")))
        assertTrue("newer version" in newer.message)
        assertIs<Decoded.Error>(UserDataBundle.decode("{not json"))
        assertIs<Decoded.Error>(UserDataBundle.decode("{\"format\":\"chorect-block\",\"version\":1}"))
        assertIs<Decoded.Error>(UserDataBundle.decode(
            "{\"format\":\"chorect-user-data\",\"version\":1,\"data\":{\"savedBeats\":[]}}"))
        // A minimal file with no sections at all is fine.
        assertEquals("Nothing imported",
            UserDataBundle.summary(ok("{\"format\":\"chorect-user-data\",\"version\":1,\"data\":{}}")))
    }

    @Test
    fun `merging scores keeps each run once and the best ten per kind`() {
        val a = ScoreRow(5, 10, 1000, 1, "progression")
        val b = ScoreRow(9, 10, 2000, 2, "progression")
        val c = ScoreRow(7, 10, 500, 3, "intervals")
        assertEquals(listOf(b, a, c), UserDataBundle.mergeScores(listOf(a), listOf(b, a, c)))
        val many = (1..12).map { ScoreRow(it, 20, 100, it.toLong(), "flavor") }
        assertEquals((12 downTo 3).toList(), UserDataBundle.mergeScores(emptyList(), many).map { it.score })
    }

    @Test
    fun `merging interval misses adds new rows in date order`() {
        val merged = UserDataBundle.mergeIntervalMisses("7,1,5,60,300;4,0,3,62,100", "4,0,3,62,100;2,1,1,64,200")
        assertEquals("4,0,3,62,100;2,1,1,64,200;7,1,5,60,300", merged)
    }

    @Test
    fun `json writer escapes like JSON stringify`() {
        assertEquals("\"a\\\"b\\\\c\\nd\\u0001é\"", MiniJson.write("a\"b\\c\nd\u0001é"))
        assertEquals("[\n  1,\n  0.25,\n  -3\n]", MiniJson.write(listOf(1.0, 0.25, -3.0)))
        assertEquals("{}", MiniJson.write(emptyMap<String, Any?>()))
        assertEquals("chorect-data-2026-12-10.json", UserDataBundle.fileName("2026-12-10T09:00:00Z"))
    }
}
