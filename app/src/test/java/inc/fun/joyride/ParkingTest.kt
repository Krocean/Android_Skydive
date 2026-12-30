package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

/** A window that can have the focus, on a clock of its own. */
private class Bench {
    var now = 1_000L
    var works = true
    /** What was asked of the window, and what was said of it. */
    val asked = ArrayList<Boolean>()
    val told = ArrayList<Pair<Boolean, Long>>()
    var stays = 0
    private val later = ArrayList<Pair<Long, () -> Unit>>()
    val parking = Parking({ asked += it; works }, { ms, what -> later += now + ms to what }, { now }, { told += it to now }) { stays++ }
    fun run(ms: Long) = repeat(ms.toInt()) { now++; later.filter { it.first <= now }.also { later -= it.toSet() }.forEach { it.second() } }
}

class ParkingTest {
    @Test fun itIsToldWhenTheFocusComesAndGoes() {
        val bench = Bench()
        bench.parking.take(true); bench.run(20); bench.parking.heard(true); bench.run(300)
        bench.parking.take(false); bench.run(15); bench.parking.heard(false); bench.run(1_000)
        assertEquals(listOf(true, false), bench.asked)
        assertEquals(listOf(true to 1_020L, false to 1_335L), bench.told)
        assertEquals(0, bench.stays)
    }

    @Test fun oneThatNeverComesIsGoneSoon() {
        val bench = Bench()
        bench.parking.take(true); bench.run(150)
        bench.parking.take(false); bench.run(1_000)
        assertEquals(listOf(false to 1_250L), bench.told)
    }

    @Test fun oneThatComesTooLateIsStillWaitedFor() {
        val bench = Bench()
        bench.parking.take(true); bench.run(150)
        bench.parking.take(false); bench.run(60)
        bench.parking.heard(true); bench.run(80)
        assertEquals("nobody says that it has gone while it is there", emptyList<Any>(), bench.told)
        bench.parking.heard(false); bench.run(1_000)
        assertEquals(listOf(false to 1_290L), bench.told)
    }

    @Test fun nobodySaysThatItIsGoneWhileItIsAskedForAgain() {
        val bench = Bench()
        bench.parking.take(true); bench.run(150)
        bench.parking.take(false); bench.run(50)
        bench.parking.take(true); bench.run(100)
        assertEquals(emptyList<Any>(), bench.told)
        bench.parking.heard(true)
        assertEquals(listOf(true to 1_300L), bench.told)
    }

    @Test fun newsOfTheTimeBeforeDoNotCount() {
        val bench = Bench()
        bench.parking.take(true); bench.run(20); bench.parking.heard(true); bench.run(100)
        bench.parking.take(false); bench.run(5); bench.parking.take(true)
        // That is about the time before.
        bench.run(5); bench.parking.heard(false)
        bench.run(5); bench.parking.heard(true); bench.run(1_000)
        assertEquals(listOf(true, true), bench.told.map { it.first })
        assertEquals(0, bench.stays)
    }

    @Test fun itDoesNotComeBackWhenSomebodyElseHasTakenIt() {
        val bench = Bench()
        bench.parking.take(true); bench.run(20); bench.parking.heard(true); bench.run(100)
        // The user has pulled down the notifications, for example.
        bench.parking.heard(false)
        assertEquals(listOf(true, false), bench.asked)
        assertEquals(listOf(true, false), bench.told.map { it.first })
        bench.run(1_000)
        assertEquals(2, bench.told.size)
    }

    @Test fun aPhoneThatDoesNotLetItGoIsNoticed() {
        val bench = Bench()
        bench.parking.take(true); bench.run(20); bench.parking.heard(true); bench.run(100)
        bench.parking.take(false); bench.run(1_000)
        assertEquals(1, bench.stays)
        assertEquals(listOf(true), bench.told.map { it.first })
    }

    @Test fun aThreadThatWasBusyIsNoPhoneThatKeepsIt() {
        // The check is older than the news of the focus, so Android runs it first.
        val bench = Bench()
        bench.parking.take(true); bench.run(20); bench.parking.heard(true); bench.run(100)
        bench.parking.take(false)
        bench.now += 500
        bench.run(1)
        bench.parking.heard(false)
        bench.run(1_000)
        assertEquals(0, bench.stays)
    }

    @Test fun withoutAWindowNothingComes() {
        val bench = Bench().apply { works = false }
        bench.parking.take(true); bench.run(150)
        bench.parking.heard(true)
        bench.parking.heard(false)
        assertEquals("whatever it was, it was not this", listOf(false), bench.told.map { it.first })
    }

    @Test fun itKeepsARecord() {
        val bench = Bench()
        assertNull(bench.parking.record)
        for (ms in listOf(20L, 40L, null)) {
            bench.parking.take(true)
            if (ms != null) { bench.run(ms); bench.parking.heard(true) }
            bench.run(100); bench.parking.take(false); bench.run(20)
            if (ms != null) bench.parking.heard(false)
            bench.run(200)
        }
        assertEquals("The focus was parked 2 of 3 times, after 30 ms, at most 40", bench.parking.record)
    }
}
