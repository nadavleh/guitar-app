package app.guitar.theory

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("drums")
class PercussionPatternTest {

    /** A non-trivial hand-built pattern (Surdo on both bar downbeats + assorted hits)
     *  for the structural tests, now that there is no built-in preset. */
    private fun samplePattern(): PercussionPattern =
        PercussionPattern.empty()
            .withCell(PercussionCatalog.Surdo, 0, 1)
            .withCell(PercussionCatalog.Surdo, 8, 1)
            .withCell(PercussionCatalog.Tamborim, 3, 0)
            .withCell(PercussionCatalog.Bongo, 5, 2)

    @Test fun `empty pattern has all silent cells`() {
        val p = PercussionPattern.empty()
        assertTrue(p.isEmpty())
        assertEquals(PercussionCatalog.DEFAULT_KIT, p.instruments)   // default kit = surdo, tamborim, bongo
        for (inst in p.instruments) {
            for (s in 0 until PERCUSSION_SLOTS) assertNull(p.voiceAt(inst, s))
        }
    }

    @Test fun `cycling a 2-voice instrument goes null to 0 to 1 to null`() {
        val inst = PercussionCatalog.Agogo  // 2 voices (not in the default kit — add it)
        var p = PercussionPattern.empty().addInstrument(inst)
        assertNull(p.voiceAt(inst, 0))
        p = p.cycled(inst, 0); assertEquals(0, p.voiceAt(inst, 0))
        p = p.cycled(inst, 0); assertEquals(1, p.voiceAt(inst, 0))
        p = p.cycled(inst, 0); assertNull(p.voiceAt(inst, 0))
    }

    @Test fun `cycling a 3-voice instrument goes null to 0 to 1 to 2 to null`() {
        var p = PercussionPattern.empty()
        val inst = PercussionCatalog.Surdo  // 3 voices
        p = p.cycled(inst, 5); assertEquals(0, p.voiceAt(inst, 5))
        p = p.cycled(inst, 5); assertEquals(1, p.voiceAt(inst, 5))
        p = p.cycled(inst, 5); assertEquals(2, p.voiceAt(inst, 5))
        p = p.cycled(inst, 5); assertNull(p.voiceAt(inst, 5))
    }

    @Test fun `cycling the 4-voice bongo wraps after voice 3`() {
        var p = PercussionPattern.empty()
        val inst = PercussionCatalog.Bongo  // 4 voices
        for (expected in 0..3) {
            p = p.cycled(inst, 9); assertEquals(expected, p.voiceAt(inst, 9))
        }
        p = p.cycled(inst, 9); assertNull(p.voiceAt(inst, 9))
    }

    @Test fun `pattern encodes and decodes round-trip`() {
        val p = samplePattern()
        val decoded = PercussionPattern.decode(p.encode())
        assertEquals(p, decoded)
        // Empty round-trips too.
        assertEquals(PercussionPattern.empty(), PercussionPattern.decode(PercussionPattern.empty().encode()))
    }

    @Test fun `non-default meter round-trips through encode-decode`() {
        val meter = PercussionMeter(bars = 4, beatsPerBar = 3, beatUnit = 4, division = 8)
        var p = PercussionPattern.empty(meter = meter)
        p = p.cycled(PercussionCatalog.Surdo, 0).cycled(PercussionCatalog.Bongo, meter.totalSlots - 1)
        assertEquals(meter.totalSlots, p.slots)
        assertEquals(p, PercussionPattern.decode(p.encode()))
    }

    @Test fun `meter derives slot counts`() {
        val m = PercussionMeter(bars = 2, beatsPerBar = 2, beatUnit = 4, division = 16)
        assertEquals(4, m.slotsPerBeat)
        assertEquals(8, m.slotsPerBar)
        assertEquals(16, m.totalSlots)
        assertEquals(PERCUSSION_SLOTS, m.totalSlots)
    }

    @Test fun `withMeter preserves cells by index and resizes`() {
        val small = PercussionPattern.empty().cycled(PercussionCatalog.Surdo, 0)
        val big = small.withMeter(PercussionMeter(bars = 4))   // 32 slots
        assertEquals(32, big.slots)
        assertEquals(0, big.voiceAt(PercussionCatalog.Surdo, 0))   // preserved
        assertNull(big.voiceAt(PercussionCatalog.Surdo, 16))       // new slot, silent
        // Shrinking back drops the extra slots.
        val backToSmall = big.withMeter(PercussionMeter())
        assertEquals(16, backToSmall.slots)
        assertEquals(0, backToSmall.voiceAt(PercussionCatalog.Surdo, 0))
    }

    @Test fun `translate rotates with wrap-around and is reversible`() {
        val p = samplePattern()
        // A full-loop shift is the identity.
        assertEquals(p, p.translated(p.slots))
        assertEquals(p, p.translated(0))
        // Shifting +3 then -3 returns the original.
        assertEquals(p, p.translated(3).translated(-3))
        // The cell that was at slot 0 lands at slot 3 after +3.
        assertEquals(p.voiceAt(PercussionCatalog.Surdo, 0),
            p.translated(3).voiceAt(PercussionCatalog.Surdo, 3))
        // Negative wraps around the end.
        assertEquals(p.voiceAt(PercussionCatalog.Surdo, 0),
            p.translated(-1).voiceAt(PercussionCatalog.Surdo, p.slots - 1))
    }

    @Test fun `translatedRow rotates one track and leaves the rest alone`() {
        // Surdo on 0, Tamborim on 1 — shifting the Surdo alone must not move the Tamborim.
        val p = PercussionPattern.empty()
            .cycled(PercussionCatalog.Surdo, 0)
            .cycled(PercussionCatalog.Tamborim, 1)
        val moved = p.translatedRow(PercussionCatalog.Surdo, 3)
        assertNull(moved.voiceAt(PercussionCatalog.Surdo, 0))
        assertEquals(p.voiceAt(PercussionCatalog.Surdo, 0), moved.voiceAt(PercussionCatalog.Surdo, 3))
        assertEquals(p.voiceAt(PercussionCatalog.Tamborim, 1), moved.voiceAt(PercussionCatalog.Tamborim, 1))
        // Wrap-around, reversibility and the whole-loop / zero identities all hold.
        assertEquals(p.voiceAt(PercussionCatalog.Surdo, 0),
            p.translatedRow(PercussionCatalog.Surdo, -1).voiceAt(PercussionCatalog.Surdo, p.slots - 1))
        assertEquals(p, p.translatedRow(PercussionCatalog.Surdo, 3).translatedRow(PercussionCatalog.Surdo, -3))
        assertEquals(p, p.translatedRow(PercussionCatalog.Surdo, p.slots))
        assertEquals(p, p.translatedRow(PercussionCatalog.Surdo, 0))
        // Shifting every row by the same amount equals a whole-pattern translate.
        val all = p.instruments.fold(p) { acc, inst -> acc.translatedRow(inst, 3) }
        assertEquals(p.translated(3), all)
    }

    @Test fun `slotMs scales with division`() {
        assertEquals(250L, PercussionTiming.slotMs(120, 8))   // eighth note at 120 = 250 ms
        assertEquals(125L, PercussionTiming.slotMs(120, 16))
        assertEquals(500L, PercussionTiming.slotMs(120, 4))
    }

    @Test fun `decode rejects malformed or out-of-range input`() {
        assertNull(PercussionPattern.decode("garbage"))
        assertNull(PercussionPattern.decode(""))
        // A surdo cell of 9 is out of range (surdo has 3 voices). The first "-" is the
        // first body cell (the meter prefix has none), so this corrupts Surdo slot 0.
        val bad = PercussionPattern.empty().encode().replaceFirst("-", "9")
        assertNull(PercussionPattern.decode(bad))
        // Accented out-of-range voice (surdo 100+9) is rejected too.
        assertNull(PercussionPattern.decode(PercussionPattern.empty().encode().replaceFirst("-", "109")))
        // Double-accent (200+) is rejected.
        assertNull(PercussionPattern.decode(PercussionPattern.empty().encode().replaceFirst("-", "201")))
    }

    @Test fun `built-in grooves decode, are non-empty, and round-trip`() {
        assertEquals(12, PercussionBuiltins.ALL.size)
        for ((name, pat) in PercussionBuiltins.ALL) {
            assertTrue(!pat.isEmpty(), "$name is empty")
            assertEquals(16, pat.slots, "$name should be the default 16-slot meter")
            assertEquals(pat, PercussionPattern.decode(pat.encode()), "$name doesn't round-trip")
            // Where a groove HAS a surdo it marks both bar downbeats. (Casa 2 is two
            // tamborims and nothing else, so this is not a property of every groove.)
            if (PercussionCatalog.Surdo in pat.instruments) {
                assertTrue(pat.voiceAt(PercussionCatalog.Surdo, 0) != null, "$name surdo bar 1")
                assertTrue(pat.voiceAt(PercussionCatalog.Surdo, 8) != null, "$name surdo bar 2")
            }
        }
    }

    /** Son 3:2 — the clave is 3-side (1, 2&, 4) then 2-side (2, 3), in 4/4 eighths. */
    @Test fun `son 3-2 clave sits on the 3-2 son clave slots`() {
        val b = PercussionBuiltins.ALL.first { it.name == "Son v2 (3:2)" }
        val claves = PercussionCatalog.byId("claves")!!
        val hits = (0 until b.pattern.slots).filter { b.pattern.voiceAt(claves, it) != null }
        assertEquals(listOf(0, 3, 6, 10, 12), hits)
        assertEquals(PercussionMeter(2, 4, 4, 8), b.pattern.meter)
        // Two-drum tumbao: the tumba sounds the bombo (2& of the 3-side = slot 5).
        val tumba = PercussionCatalog.byId("tumba")!!
        assertEquals(listOf(5), (0 until b.pattern.slots).filter { b.pattern.voiceAt(tumba, it) != null })
    }

    /** Son v1 — the 2:3 chart: clave 2-side (2, 3) then 3-side (1, 2&, 4), tumba on
     *  bar 2's 2& and 3. Pinned here and in chorect-web/test/verify.ts. */
    /** Son v1 on the 2:3 rumba clave (3-side 1, 2&, 4&). Mirrored in verify.ts. */
    @Test fun `son v1 rumba-clave variant, exactly`() {
        val b = PercussionBuiltins.ALL.first { it.name == "Rumba v1 (2:3)" }
        assertEquals(140, b.bpm)
        assertEquals("M:2,4,4,8;claves%60=-,-,0,-,0,-,-,-,0,-,-,0,-,-,-,0|timbales%60=102,-,102,-,2,102,-,102,102,-,2,102,-,102,-,102|conga%60=1,3,2,3,1,3,0,0,1,3,2,-,-,3,0,0|tumba%60=-,-,-,-,-,-,-,-,-,-,-,0,0,-,-,-|cowbell%60!Campana=0,-,1,-,0,-,1,1,0,-,1,1,0,-,1,1", b.pattern.encode())
    }

    @Test fun `every son and rumba groove has the campana, opposite the clave side`() {
        val grooves = PercussionBuiltins.ALL.filter { it.name.startsWith("Son") || it.name.startsWith("Rumba") }
        assertEquals(3, grooves.size)
        for (b in grooves) {
            val bell = b.pattern.instruments.first { it.id == "cowbell" }
            assertEquals("Campana", bell.displayName, b.name)
            // The 2-side rests on 2& (slot 3 in bar 1 for 2:3, slot 11 in bar 2 for 3:2).
            val restSlot = if (b.name.contains("(3:2)")) 11 else 3
            assertEquals(null, b.pattern.voiceAt(bell, restSlot), b.name)
            assertEquals(11, (0 until 16).count { b.pattern.voiceAt(bell, it) != null }, b.name)
        }
    }

    @Test fun `son v1 is the 2-3 chart, exactly`() {
        val b = PercussionBuiltins.ALL.first { it.name == "Son v1 (2:3)" }
        assertEquals(140, b.bpm)
        assertEquals(
            "M:2,4,4,8;claves%60=-,-,0,-,0,-,-,-,0,-,-,0,-,-,0,-|timbales%60=102,-,102,-,2,102,-,102,102,-,2,102,-,102,-,2|conga%60=1,3,2,3,1,3,0,0,1,3,2,-,-,3,0,0|tumba%60=-,-,-,-,-,-,-,-,-,-,-,0,0,-,-,-|cowbell%60!Campana=0,-,1,-,0,-,1,1,0,-,1,1,0,-,1,1",
            b.pattern.encode(),
        )
    }

    /** Nadav's Casa 2 export, the one groove with NO SURDO: two tamborims, the
     *  first at 97 %. Pinned here and in chorect-web/test/verify.ts. */
    @Test fun `the Casa 2 cavaco levada groove is in the list, exactly as exported`() {
        val b = PercussionBuiltins.ALL.first { it.name == "Casa 2 — Cavaco Levada" }
        assertEquals(92, b.bpm)
        assertEquals(
            "M:2,2,4,16;tamborim%97=0,-,0,1,2,0,-,0,1,2,0,1,0,-,0,1|tamborim#2=0,-,1,0,1,0,-,0,1,0,-,0,1,0,0,1",
            b.pattern.encode(),
        )
        assertTrue(PercussionCatalog.Surdo !in b.pattern.instruments)
    }

    /** Nadav's tan-tan study, pinned exactly as his saved beat exported it
     *  (`Tantan_*.chorect.json`, 67 BPM straight); NL + downbeat were removed.
     *  Mirrored in verify.ts. */
    @Test fun `only the Tantan teleco offbeat groove is in the list, exactly as exported`() {
        assertTrue(PercussionBuiltins.ALL.none { it.name == "Tantan Teleco NL" || it.name == "Tantan Telco downbeat" })
        val expected = mapOf(
            "Tantan Telecoteco" to
                "M:2,2,4,16;surdo=1,-,-,2,0,-,-,2,1,-,-,2,0,-,-,2|tamborim=-,0,-,0,-,-,0,3002,0,-,0,-,0,-,-,0",
        )
        for ((name, encoded) in expected) {
            val b = PercussionBuiltins.ALL.first { it.name == name }
            assertEquals(67, b.bpm, name)
            assertEquals(encoded, b.pattern.encode(), name)
        }
        // The offbeat variant's one dynamics cell survives: a 25 % tamborim TAP on
        // the "a" of beat 2 (slot 7, voice 2, dyn level 3).
        val off = PercussionBuiltins.TANTAN_TELECO_OFFBEAT
        assertEquals(2, off.voiceAt(PercussionCatalog.Tamborim, 7))
        assertEquals(3, off.dynLevelAt(PercussionCatalog.Tamborim, 7))
    }

    @Test fun `bongo grooves name their tamborim track Tamborim-Tresillo, and the name round-trips`() {
        for (b in PercussionBuiltins.ALL.filter { it.name.endsWith("(Bongo)") }) {
            val tamb = b.pattern.instruments.first { it.id == "tamborim" }
            assertEquals("Tamborim-Tresillo", tamb.displayName, b.name)
            val rt = PercussionPattern.decode(b.pattern.encode())!!
            assertEquals("Tamborim-Tresillo", rt.instruments.first { it.id == "tamborim" }.displayName)
            assertEquals(b.pattern, rt)
        }
        // A default-named track carries no suffix.
        assertTrue("!" !in PercussionPattern.empty().encode())
    }

    @Test fun `Samba Clap became the two-bar Tresillo track preset`() {
        assertTrue(PercussionBuiltins.STUDY.none { it.name.startsWith("Samba Clap") })
        val t = PercussionBuiltins.presetByLabel("Tresillo")!!
        assertEquals(PercussionCatalog.Tamborim, t.instrument)
        assertEquals(listOf(0, 3, 6, 8, 11, 14), t.template.indices.filter { t.template[it] != null })
    }

    @Test fun `beat file round-trips name, tempo, swing, and pattern`() {
        val original = BeatFile("Arrasta-pé", bpm = 100, swing = 25, pattern = PercussionBuiltins.ARRASTA_PE)
        val parsed = BeatFile.decode(original.encode())
        assertEquals("Arrasta-pé", parsed?.name)
        assertEquals(100, parsed?.bpm)
        assertEquals(25, parsed?.swing)
        assertEquals(PercussionBuiltins.ARRASTA_PE, parsed?.pattern)
    }

    @Test fun `preset track fills a new or cloned row and study patterns are valid`() {
        // Preset onto a kit that lacks the instrument: lands on the base id.
        val marcacao = PercussionBuiltins.PRESET_TRACKS.first { it.instrument.id == "surdo" }
        val empty = PercussionPattern.empty(listOf(PercussionCatalog.Tamborim))
        val p1 = empty.withPresetTrack(marcacao.instrument, marcacao.template)
        assertEquals(listOf("tamborim", "surdo"), p1.instruments.map { it.id })
        assertEquals(marcacao.template, p1.grid.getValue("surdo"))
        // Preset onto a kit that has it: lands on a clone with the same row.
        val p2 = p1.withPresetTrack(marcacao.instrument, marcacao.template)
        assertEquals(listOf("tamborim", "surdo", "surdo#2"), p2.instruments.map { it.id })
        assertEquals(marcacao.template, p2.grid.getValue("surdo#2"))
        assertEquals(p2, PercussionPattern.decode(p2.encode()))

        // Every study groove decodes, is non-empty, and round-trips (incl. openings).
        for (b in PercussionBuiltins.STUDY) {
            assertTrue(!b.pattern.isEmpty(), "${b.name} is empty")
            assertEquals(b.pattern, PercussionPattern.decode(b.pattern.encode()), "${b.name} doesn't round-trip")
            b.opening?.let { assertEquals(it, PercussionPattern.decode(it.encode()), "${b.name} opening doesn't round-trip") }
        }
        // The entrada combos were removed — no study groove carries an opening now
        // (entradas are built by adding an entrada preset as the opening).
        assertEquals(0, PercussionBuiltins.STUDY.count { it.opening != null })
    }

    @Test fun `per-track swing round-trips, rides clones and drops with the track`() {
        val reta = PercussionBuiltins.PRESET_TRACKS.first { it.label == "Pandeiro — Reta" }
        var p = PercussionPattern.empty(listOf(PercussionCatalog.Tamborim))
            .withPresetTrack(reta.instrument, reta.template, reta.swing)
        assertEquals(50, p.trackSwing["pandeiro"])          // the preset's swing landed on the TRACK
        assertTrue(p.encode().contains("pandeiro@50="))     // encoded as an id suffix
        assertEquals(p, PercussionPattern.decode(p.encode()))
        // Explicit set/clear; clearing removes the map entry (and the suffix).
        p = p.withTrackSwing("tamborim", 50)
        assertEquals(p, PercussionPattern.decode(p.encode()))
        p = p.withTrackSwing("tamborim", 0)
        assertTrue(!p.encode().contains("tamborim@"))
        // Duplicating a swung track copies its swing; removing the track drops it.
        val dup = p.duplicatedTrack(PercussionCatalog.Pandeiro)
        assertEquals(50, dup.trackSwing["pandeiro#2"])
        assertEquals(dup, PercussionPattern.decode(dup.encode()))
        val removed = p.removeInstrument(PercussionCatalog.Pandeiro)
        assertTrue(removed.trackSwing.isEmpty())
    }

    @Test fun `per-track volume rides the id suffix and combines with swing`() {
        var p = PercussionPattern.empty(listOf(PercussionCatalog.Agogo, PercussionCatalog.Pandeiro))
            .withTrackVolume("agogo", 20)
        assertEquals(20, p.trackVolumeOf("agogo"))
        assertEquals(100, p.trackVolumeOf("pandeiro"))
        assertTrue(p.encode().contains("agogo%20="))
        assertEquals(p, PercussionPattern.decode(p.encode()))
        // Swing + volume combine on one head: "id@sw%vol".
        p = p.withTrackSwing("pandeiro", 33).withTrackVolume("pandeiro", 50)
        assertTrue(p.encode().contains("pandeiro@33%50="))
        assertEquals(p, PercussionPattern.decode(p.encode()))
        // Setting 100 clears the entry; removing the track drops it.
        assertTrue(!p.withTrackVolume("agogo", 100).encode().contains("agogo%"))
        assertTrue(p.removeInstrument(PercussionCatalog.Agogo).trackVolume.containsKey("agogo").not())
        // The samba bell line lives in the phrase library (add on demand).
        assertEquals("agogo",
            PercussionBuiltins.PRESET_TRACKS.first { it.label == "Agogô — Samba" }.instrument.id)
    }

    @Test fun `duplicated track clones the instrument and round-trips`() {
        val p = PercussionBuiltins.BATIDA_CAVACO_1.duplicatedTrack(PercussionCatalog.Surdo)
        assertEquals(listOf("surdo", "surdo#2", "tamborim", "bongo"), p.instruments.map { it.id })
        val clone = p.instruments[1]
        assertEquals("Surdo 2", clone.displayName)
        assertEquals(PercussionCatalog.Surdo.voices, clone.voices)
        // The row is copied.
        assertEquals(p.grid.getValue("surdo"), p.grid.getValue("surdo#2"))
        // Encode/decode reconstructs the clone (resolve() on "surdo#2").
        assertEquals(p, PercussionPattern.decode(p.encode()))
        // Duplicating again numbers the next clone #3.
        val p2 = p.duplicatedTrack(clone)
        assertEquals(listOf("surdo", "surdo#2", "surdo#3", "tamborim", "bongo"), p2.instruments.map { it.id })
    }

    @Test fun `saved beat round-trips with and without an opening`() {
        val plain = SavedBeat(PercussionBuiltins.XOTE)
        assertEquals(plain, SavedBeat.decode(plain.encode()))
        assertTrue(!plain.encode().contains(SavedBeat.SEP))

        val withOpening = SavedBeat(PercussionBuiltins.XOTE, PercussionBuiltins.BATIDA_CAVACO_1)
        assertEquals(withOpening, SavedBeat.decode(withOpening.encode()))
        // A plain (pre-opening) encoded value still decodes — back-compat.
        assertEquals(plain, SavedBeat.decode(PercussionBuiltins.XOTE.encode()))
    }

    @Test fun `saved beat round-trips notes, with escaping, with and without an opening`() {
        val notes = "Xote feel:\nlean on beat 2 ~ 80 BPM works, 100% swing doesn't"
        val notesOnly = SavedBeat(PercussionBuiltins.XOTE, notes = notes)
        assertEquals(notesOnly, SavedBeat.decode(notesOnly.encode()))
        // Newlines must not survive into the encoded value (the store is newline-delimited).
        assertTrue(!notesOnly.encode().contains("\n"))

        val full = SavedBeat(PercussionBuiltins.XOTE, PercussionBuiltins.BATIDA_CAVACO_1, notes)
        assertEquals(full, SavedBeat.decode(full.encode()))

        // BeatFile carries notes through its JSON too.
        val bf = BeatFile("x", 80, 0, PercussionBuiltins.XOTE, notes = notes)
        assertEquals(notes, BeatFile.decode(bf.encode())?.notes)
    }

    @Test fun `beat file round-trips an opening`() {
        val original = BeatFile("Entrada study", 80, 0, PercussionBuiltins.XOTE, PercussionBuiltins.BATIDA_CAVACO_1)
        val parsed = BeatFile.decode(original.encode())
        assertEquals(PercussionBuiltins.XOTE, parsed?.pattern)
        assertEquals(PercussionBuiltins.BATIDA_CAVACO_1, parsed?.opening)
        // A file without the optional key parses with a null opening.
        val noOpening = BeatFile.decode(BeatFile("x", 80, 0, PercussionBuiltins.XOTE).encode())
        assertEquals(null, noOpening?.opening)
    }

    @Test fun `beat file parses web-style JSON with reordered keys and spacing`() {
        // Mimics chorect-web's JSON.stringify output shape (2-space indent).
        val json = """
            {
              "format": "chorect-beat",
              "version": 1,
              "name": "Xote",
              "bpm": 90,
              "swing": 0,
              "pattern": "${PercussionBuiltins.XOTE.encode()}"
            }
        """.trimIndent()
        val parsed = BeatFile.decode(json)
        assertEquals("Xote", parsed?.name)
        assertEquals(90, parsed?.bpm)
        assertEquals(PercussionBuiltins.XOTE, parsed?.pattern)
        // Garbage / wrong format is rejected.
        assertNull(BeatFile.decode("""{"format":"nope","pattern":"x"}"""))
        assertNull(BeatFile.decode("not json at all"))
    }

    // ---- Accents ----

    @Test fun `accent toggles on a hit, survives voice cycling, and round-trips`() {
        val surdo = PercussionCatalog.Surdo
        var p = PercussionPattern.empty().cycled(surdo, 0)     // voice 0, plain
        assertTrue(!p.isAccented(surdo, 0))
        p = p.accentToggled(surdo, 0)
        assertTrue(p.isAccented(surdo, 0))
        assertEquals(0, p.voiceAt(surdo, 0))                    // voice unchanged
        // Cycling to the next voice keeps the accent…
        p = p.cycled(surdo, 0)
        assertEquals(1, p.voiceAt(surdo, 0))
        assertTrue(p.isAccented(surdo, 0))
        // …and encode/decode preserves it.
        val rt = PercussionPattern.decode(p.encode())!!
        assertTrue(rt.isAccented(surdo, 0))
        assertEquals(1, rt.voiceAt(surdo, 0))
        // Toggling off works; toggling a silent cell is a no-op.
        assertTrue(!p.accentToggled(surdo, 0).isAccented(surdo, 0))
        assertEquals(p, p.accentToggled(surdo, 5))
    }

    @Test fun `cycling one cell does not disturb the others`() {
        var p = PercussionPattern.empty().cycled(PercussionCatalog.Tamborim, 2)
        p = p.cycled(PercussionCatalog.Tamborim, 7)
        assertEquals(0, p.voiceAt(PercussionCatalog.Tamborim, 2))
        assertEquals(0, p.voiceAt(PercussionCatalog.Tamborim, 7))
        assertNull(p.voiceAt(PercussionCatalog.Tamborim, 3))
    }

    @Test fun `clearedRow wipes only that instrument`() {
        var p = samplePattern()
        p = p.clearedRow(PercussionCatalog.Bongo)
        assertTrue((0 until PERCUSSION_SLOTS).all { p.voiceAt(PercussionCatalog.Bongo, it) == null })
        // Surdo still has its downbeat hits
        assertTrue((0 until PERCUSSION_SLOTS).any { p.voiceAt(PercussionCatalog.Surdo, it) != null })
    }

    @Test fun `default kit is surdo tamborim bongo`() {
        val p = PercussionPattern.empty()
        assertEquals(listOf("surdo", "tamborim", "bongo"), p.instruments.map { it.id })
    }

    @Test fun `movedInstrument reorders the kit without touching the grid`() {
        val p = samplePattern()                        // surdo, tamborim, bongo
        val moved = p.movedInstrument(0, 2)            // surdo → end
        assertEquals(listOf("tamborim", "bongo", "surdo"), moved.instruments.map { it.id })
        // The grid is preserved — surdo still hits slots 0 and 8.
        assertEquals(1, moved.voiceAt(PercussionCatalog.Surdo, 0))
        assertEquals(1, moved.voiceAt(PercussionCatalog.Surdo, 8))
        assertEquals(p, moved.movedInstrument(2, 0))   // reversible
    }

    @Test fun `addInstrument appends a silent row and removeInstrument drops it`() {
        val cuica = PercussionCatalog.byId("cuica")!!
        var p = PercussionPattern.empty()
        assertTrue(!p.hasInstrument(cuica))
        p = p.addInstrument(cuica)
        assertTrue(p.hasInstrument(cuica))
        assertEquals(PercussionCatalog.DEFAULT_KIT.size + 1, p.instruments.size)
        assertEquals(cuica, p.instruments.last())              // appended at the end
        for (s in 0 until p.slots) assertNull(p.voiceAt(cuica, s))   // silent row
        // Adding again is a no-op.
        assertEquals(p, p.addInstrument(cuica))
        // Removing drops the row.
        val back = p.removeInstrument(cuica)
        assertTrue(!back.hasInstrument(cuica))
        assertEquals(PercussionCatalog.DEFAULT_KIT.map { it.id }, back.instruments.map { it.id })
    }

    @Test fun `pattern with an added instrument round-trips through encode-decode`() {
        val caxixi = PercussionCatalog.byId("caxixi")!!
        val p = PercussionPattern.empty()
            .addInstrument(caxixi)
            .cycled(caxixi, 2)
            .cycled(PercussionCatalog.Surdo, 0)
        assertEquals(p, PercussionPattern.decode(p.encode()))
    }

    @Test fun `decode skips rows whose instrument id is unknown`() {
        val p = PercussionPattern.empty().cycled(PercussionCatalog.Surdo, 0)
        // Inject a bogus instrument row into the encoded string.
        val encoded = p.encode() + "|bogus=" + (0 until p.slots).joinToString(",") { "-" }
        val decoded = PercussionPattern.decode(encoded)!!
        assertEquals(p.instruments.map { it.id }, decoded.instruments.map { it.id })  // bogus dropped
        assertEquals(0, decoded.voiceAt(PercussionCatalog.Surdo, 0))
    }

    @Test fun `slot and loop timing at 120 bpm`() {
        // quarter = 500 ms, sixteenth = 125 ms, loop = 16 * 125 = 2000 ms
        assertEquals(125L, PercussionTiming.slotMs(120))
        assertEquals(2000L, PercussionTiming.loopMs(120))
    }

    private val swingMeter = PercussionMeter.DEFAULT  // 2/4, 1/16 → four 16ths per beat

    @Test fun `zero swing keeps every slot straight`() {
        for (s in 0 until PERCUSSION_SLOTS) {
            assertEquals(PercussionTiming.slotMs(120), PercussionTiming.swungSlotMs(s, 120, 0, swingMeter))
        }
    }

    @Test fun `full Hemiola swing delays the 2nd and anticipates the 4th toward hemiola`() {
        val m = SwingModel.Hemiola
        val base = PercussionTiming.slotMs(120)
        val d0 = PercussionTiming.swungSlotMs(0, 120, 100, swingMeter, m)  // 1st → 2nd
        val d1 = PercussionTiming.swungSlotMs(1, 120, 100, swingMeter, m)  // 2nd → 3rd
        val d2 = PercussionTiming.swungSlotMs(2, 120, 100, swingMeter, m)  // 3rd → 4th
        val d3 = PercussionTiming.swungSlotMs(3, 120, 100, swingMeter, m)  // 4th → next beat
        assertTrue(d0 > base, "1st→2nd gap $d0 should stretch (2nd delayed toward 1/3)")
        assertTrue(d1 < base, "2nd→3rd gap $d1 should shrink")
        assertTrue(d3 > base, "4th→beat gap $d3 should stretch (4th pulled to 2/3)")
        assertEquals(d0 + d1 + d2 + d3, base * 4)  // beat length intact
    }

    @Test fun `full Hemiola swing onsets sit at the hemiola positions`() {
        // Hemiola at 100 %: the four 16ths sit at [0, 1/3, 1/2, 2/3] of the beat,
        // i.e. slot-unit positions [0, 4/3, 2, 8/3].
        val m = SwingModel.Hemiola
        val base = PercussionTiming.slotMs(120)   // 125 ms
        fun onset(slot: Int) = (0 until slot).sumOf { PercussionTiming.swungSlotMs(it, 120, 100, swingMeter, m) }
        assertEquals(0L, onset(0))                                 // 1st at the beat
        assertEquals(Math.round((4.0 / 3.0) * base), onset(1))      // 2nd at 1/3
        assertEquals(2 * base, onset(2))                            // 3rd stays at 1/2
        assertEquals(Math.round((8.0 / 3.0) * base), onset(3))      // 4th at 2/3
    }

    @Test fun `Static swing sits at 0, 25, 45, 70 percent at any swing above 0`() {
        val m = SwingModel.Static
        val base = PercussionTiming.slotMs(120)   // 125 ms, beat = 500 ms
        for (pct in listOf(1, 50, 100)) {
            fun onset(slot: Int) = (0 until slot).sumOf { PercussionTiming.swungSlotMs(it, 120, pct, swingMeter, m) }
            assertEquals(listOf(0L, 125L, 225L, 350L, 500L), (0..4).map { onset(it) })   // 0, .25, .45, .70, 1
        }
        // 0 % stays straight (the slider is still the on/off switch).
        assertEquals(base, PercussionTiming.swungSlotMs(2, 120, 0, swingMeter, m))
    }

    @Test fun `full Brazilian swing delays the 2nd half as far as it anticipates the 3rd and 4th`() {
        // Brazilian at 100 %: [0, 7/24, 5/12, 2/3] of the beat = slot units [0, 7/6, 5/3, 8/3].
        val m = SwingModel.Brazilian
        val base = PercussionTiming.slotMs(120)   // 125 ms
        fun onset(slot: Int) = (0 until slot).sumOf { PercussionTiming.swungSlotMs(it, 120, 100, swingMeter, m) }
        assertEquals(0L, onset(0))
        assertEquals(Math.round((7.0 / 6.0) * base), onset(1))      // 2nd at 7/24
        assertEquals(Math.round((5.0 / 3.0) * base), onset(2))      // 3rd at 5/12
        assertEquals(Math.round((8.0 / 3.0) * base), onset(3))      // 4th at 2/3
        assertEquals(onset(4), base * 4)                            // beat length intact
        assertEquals(PercussionTiming.swingOffset(2, 0.6, m), PercussionTiming.swingOffset(3, 0.6, m), 1e-12)
    }

    @Test fun `swing pattern repeats every beat`() {
        for (s in 0 until 4) {
            assertEquals(
                PercussionTiming.swungSlotMs(s, 120, 70, swingMeter),
                PercussionTiming.swungSlotMs(s + 4, 120, 70, swingMeter),
            )
        }
    }

    @Test fun `swing preserves total loop length`() {
        val total = (0 until PERCUSSION_SLOTS).sumOf { PercussionTiming.swungSlotMs(it, 120, 100, swingMeter) }
        assertTrue(kotlin.math.abs(total - PercussionTiming.loopMs(120)) <= PERCUSSION_SLOTS.toLong())
    }

    @Test fun `swing does nothing unless the division is sixteenth notes`() {
        // 1/8 division: a beat is two 8ths, not four 16ths → no swing at any level.
        val eighths = PercussionMeter(division = 8)
        for (s in 0 until eighths.totalSlots) {
            assertEquals(PercussionTiming.slotMs(120, 8), PercussionTiming.swungSlotMs(s, 120, 100, eighths))
        }
        // 1/32 division likewise untouched.
        val thirtyseconds = PercussionMeter(division = 32)
        assertEquals(PercussionTiming.slotMs(120, 32), PercussionTiming.swungSlotMs(1, 120, 100, thirtyseconds))
    }

    @Test fun `swing offsets match each model's definition at full swing`() {
        val s = 1.0
        val d = 1.0 / 3.0   // 2nd-16th shift toward the hemiola third (1/12 beat = 1/3 slot)
        // Hemiola: 2nd +d, 4th -d, 1st/3rd fixed.
        assertEquals(0.0, PercussionTiming.swingOffset(0, s, SwingModel.Hemiola))
        assertEquals(d, PercussionTiming.swingOffset(1, s, SwingModel.Hemiola), 1e-9)
        assertEquals(0.0, PercussionTiming.swingOffset(2, s, SwingModel.Hemiola))
        assertEquals(-d, PercussionTiming.swingOffset(3, s, SwingModel.Hemiola), 1e-9)
        // Default: 1st +d/2, 2nd +d, 3rd fixed, 4th -d/2.
        assertEquals(d / 2, PercussionTiming.swingOffset(0, s, SwingModel.Default), 1e-9)
        assertEquals(d, PercussionTiming.swingOffset(1, s, SwingModel.Default), 1e-9)
        assertEquals(0.0, PercussionTiming.swingOffset(2, s, SwingModel.Default))
        assertEquals(-d / 2, PercussionTiming.swingOffset(3, s, SwingModel.Default), 1e-9)
    }

    @Test fun `every swing model keeps slot durations strictly positive (monotonic onsets)`() {
        val m = PercussionMeter(bars = 2, beatsPerBar = 2, beatUnit = 4, division = 16)
        for (model in SwingModel.entries) {
            for (pct in intArrayOf(0, 25, 50, 75, 100)) {
                for (slot in 0 until 16) {
                    assertTrue(
                        PercussionTiming.swungSlotMs(slot, 120, pct, m, model) >= 1L,
                        "non-positive slot for $model @$pct% slot $slot",
                    )
                }
            }
        }
    }
}
