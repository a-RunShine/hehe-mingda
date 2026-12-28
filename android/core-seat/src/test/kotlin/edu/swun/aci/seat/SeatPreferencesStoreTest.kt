package edu.swun.aci.seat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeatPreferencesStoreTest {

    private class MemoryPort(initial: String? = null) : SeatPreferencesPort {
        var raw: String? = initial
        override fun readRaw(): String? = raw
        override fun writeRaw(raw: String) {
            this.raw = raw
        }
        override fun clear() {
            raw = null
        }
    }

    @Test
    fun `缺失与损坏严格区分`() {
        assertEquals(SeatPreferencesLoad.Missing, SeatPreferencesCodec.decode(null))
        assertTrue(SeatPreferencesCodec.decode("") is SeatPreferencesLoad.Corrupt)
        assertTrue(SeatPreferencesCodec.decode("   ") is SeatPreferencesLoad.Corrupt)
        assertTrue(SeatPreferencesCodec.decode("{not json") is SeatPreferencesLoad.Corrupt)
        assertTrue(SeatPreferencesCodec.decode("[]") is SeatPreferencesLoad.Corrupt)
        assertTrue(SeatPreferencesCodec.decode("{}") is SeatPreferencesLoad.Corrupt)
    }

    @Test
    fun `不支持的schema版本与越界值都显式报损坏`() {
        val valid = SeatPreferencesCodec.encode(SeatPreferences.DEFAULT)
        assertEquals(SeatPreferencesLoad.Loaded(SeatPreferences.DEFAULT), SeatPreferencesCodec.decode(valid))

        val wrongVersion = valid.replace("\"schemaVersion\":2", "\"schemaVersion\":3")
        assertTrue(wrongVersion != valid)
        val versionLoad = SeatPreferencesCodec.decode(wrongVersion)
        assertTrue(versionLoad is SeatPreferencesLoad.Corrupt)
        assertTrue((versionLoad as SeatPreferencesLoad.Corrupt).reason.contains("版本"))

        val badSeat = valid.replace("\"candidateSeats\":[]", "\"candidateSeats\":[\"999\"]")
        assertTrue(SeatPreferencesCodec.decode(badSeat) is SeatPreferencesLoad.Corrupt)

        val duplicate = valid.replace("\"candidateSeats\":[]", "\"candidateSeats\":[\"001\",\"001\"]")
        assertTrue(SeatPreferencesCodec.decode(duplicate) is SeatPreferencesLoad.Corrupt)

        val badPeriod = valid.replace("\"studyStartMinute\":480", "\"studyStartMinute\":470")
        assertTrue(SeatPreferencesCodec.decode(badPeriod) is SeatPreferencesLoad.Corrupt)

        val badRoom = valid.replace("\"roomId\":12611", "\"roomId\":0")
        assertTrue(SeatPreferencesCodec.decode(badRoom) is SeatPreferencesLoad.Corrupt)
    }

    @Test
    fun `保存再读取保留前导零_开关_阅览室与学习时段`() {
        val prefs = SeatPreferences(
            enabled = true,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("001", "010", "540"),
            studyPeriod = StudyPeriod(7 * 60 + 30, 21 * 60 + 30),
        )
        val encoded = SeatPreferencesCodec.encode(prefs)
        assertEquals(SeatPreferencesLoad.Loaded(prefs), SeatPreferencesCodec.decode(encoded))
        assertTrue(encoded.contains("\"001\""))
    }

    @Test
    fun `存储缺失时返回Missing_损坏时显式报错_重置后回到缺失`() {
        val port = MemoryPort(null)
        val store = SeatPreferencesStore(port)
        assertEquals(SeatPreferencesLoad.Missing, store.load())

        val prefs = SeatPreferences(
            enabled = false,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("001"),
            studyPeriod = StudyPeriod.DEFAULT,
        )
        assertEquals(SeatPreferencesSaveResult.Saved, store.save(prefs))
        assertEquals(SeatPreferencesLoad.Loaded(prefs), store.load())

        port.raw = "{broken"
        assertTrue(store.load() is SeatPreferencesLoad.Corrupt)

        store.reset()
        assertEquals(SeatPreferencesLoad.Missing, store.load())
    }

    @Test
    fun `保存前校验拒绝未规范座位号_空候选允许保存`() {
        val port = MemoryPort(null)
        val store = SeatPreferencesStore(port)

        val invalid = SeatPreferences(
            enabled = false,
            room = SeatRooms.NAN_GUAN_2F_B,
            candidateSeats = listOf("1"),
            studyPeriod = StudyPeriod.DEFAULT,
        )
        val rejected = store.save(invalid) as SeatPreferencesSaveResult.Rejected
        assertTrue(rejected.errors.contains(SeatPreferenceError.INVALID_SEAT_NUMBER))
        assertEquals(null, port.raw)

        val emptyCandidates = invalid.copy(candidateSeats = emptyList())
        assertEquals(SeatPreferencesSaveResult.Saved, store.save(emptyCandidates))
        assertEquals(SeatPreferencesLoad.Loaded(emptyCandidates), store.load())
    }
}
