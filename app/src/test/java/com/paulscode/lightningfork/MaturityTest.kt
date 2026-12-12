package com.paulscode.lightningfork

import com.paulscode.lightningfork.data.AmountUnit
import com.paulscode.lightningfork.net.ActivityItem
import com.paulscode.lightningfork.net.OnchainBalance
import com.paulscode.lightningfork.net.OnchainMaturing
import com.paulscode.lightningfork.util.Format
import com.paulscode.lightningfork.util.Maturity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/** Mined coins still maturing: the waits and sentences, as the dashboard says them. */
class MaturityTest {
    @Before fun english() { Format.localeOverride = Locale.US }
    @After fun reset() { Format.localeOverride = null }

    @Test fun waits_read_rounded_and_hedged() {
        assertEquals("less than an hour", Format.maturityWait(2))
        assertEquals("about an hour", Format.maturityWait(3))
        assertEquals("about an hour", Format.maturityWait(6))
        assertEquals("about 2 hours", Format.maturityWait(12))
        // The unit comes from the rounded count: 431 and 432 blocks both
        // read as 3 days, never 72 hours.
        assertEquals("about 3 days", Format.maturityWait(431))
        assertEquals("about 3 days", Format.maturityWait(432))
        assertEquals("about 2 weeks", Format.maturityWait(14 * 144))
        assertEquals("about 6 weeks", Format.maturityWait(6480))
        assertEquals("about 6 months", Format.maturityWait(25920))
        assertEquals("within the hour", Format.maturityWhen(1))
        assertEquals("in about 6 weeks", Format.maturityWhen(6480))
    }

    @Test fun no_wait_reads_as_a_count_of_the_unit_above() {
        val limit = mapOf("hour" to 72, "day" to 14, "week" to 10, "month" to Int.MAX_VALUE)
        for (blocks in 3L..60_000L) {
            val text = Format.maturityWait(blocks)
            val m = Regex("^about (\\d+|an?) (hour|day|week|month)s?$").find(text)
            assertTrue("$blocks: $text", m != null)
            val count = m!!.groupValues[1].toIntOrNull() ?: 1
            assertTrue("$blocks: $text", count >= 1 && count < limit.getValue(m.groupValues[2]))
        }
    }

    private fun onchain(immature: Long, maturing: OnchainMaturing?) =
        OnchainBalance(confirmedSat = 50_000_000, immatureSat = immature, maturing = maturing)

    @Test fun the_balance_and_send_lines() {
        val one = OnchainMaturing(coins = 1, firstSpendableHeight = 3874, lastSpendableHeight = 3874, blocksUntilFirst = 66)
        val two = OnchainMaturing(coins = 2, firstSpendableHeight = 3874, lastSpendableHeight = 3905, blocksUntilFirst = 66)
        val syncing = OnchainMaturing(coins = 2, firstSpendableHeight = 3874, lastSpendableHeight = 3905, blocksUntilFirst = null)
        val sats = AmountUnit.Sats
        assertNull(Maturity.balanceLine(onchain(0, null), sats))
        assertEquals("Not in your balance yet: 149 sats from mining, spendable in about 11 hours", Maturity.balanceLine(onchain(149, one), sats))
        assertEquals("Not in your balance yet: 298 sats from mining, the first spendable in about 11 hours", Maturity.balanceLine(onchain(298, two), sats))
        assertEquals("Not in your balance yet: 298 sats from mining, still maturing", Maturity.balanceLine(onchain(298, syncing), sats))
        // An older dashboard sends the amount but not when.
        assertEquals("Not in your balance yet: 298 sats from mining, still maturing", Maturity.balanceLine(onchain(298, null), sats))
        assertEquals("Still maturing: 298 sats from mining, not included (the first spendable in about 11 hours).", Maturity.sendLine(onchain(298, two), sats))
        assertEquals("Still maturing: 149 sats from mining, not included (spendable in about 11 hours).", Maturity.sendLine(onchain(149, one), sats))
        assertNull(Maturity.sendLine(onchain(0, null), sats))
    }

    private fun item(mined: Boolean, spendable: Long, blocks: Long?) = ActivityItem(
        id = "tx:a", kind = "onchain", direction = "in", amountSat = 149, status = "confirmed",
        mined = mined, spendableHeight = spendable, blocksUntilSpendable = blocks,
    )

    @Test fun a_maturing_reward_says_so_in_the_list() {
        assertEquals("Maturing", Maturity.status(item(true, 3905, 97)))
        assertEquals("Spendable in about 16 hours", Maturity.whenLine(item(true, 3905, 97)))
        assertEquals("Spendable within the hour", Maturity.whenLine(item(true, 3905, 1)))
        // Not known: the pill, and when it came.
        assertEquals("Maturing", Maturity.status(item(true, 3905, null)))
        assertNull(Maturity.whenLine(item(true, 3905, null)))
        // Spendable now, or not a reward: nothing.
        assertNull(Maturity.status(item(true, 3905, 0)))
        assertNull(Maturity.whenLine(item(true, 3905, 0)))
        assertNull(Maturity.status(item(false, 0, null)))
        // A reward from a dashboard that doesn't say from which block.
        assertNull(Maturity.status(item(true, 0, null)))
    }
}
