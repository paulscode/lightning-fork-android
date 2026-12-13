package com.paulscode.lightningfork.util

import com.paulscode.lightningfork.R
import com.paulscode.lightningfork.data.AmountUnit
import com.paulscode.lightningfork.net.ActivityItem
import com.paulscode.lightningfork.net.OnchainBalance

/**
 * What the app says about coins mined straight to the node's wallet: they
 * can't be spent until a spend of them would relay, which on this chain can
 * take months, and they are in no balance until then. Worded as the dashboard
 * words them, from the figures its API gives (onchain.immatureSat and
 * onchain.maturing; an activity item's blocksUntilSpendable).
 */
object Maturity {
    private fun text(id: Int, vararg args: Any, english: String): String =
        Format.res?.getString(id, *args) ?: english

    /** When they can be spent: "spendable in about 3 weeks", or null when not known. */
    private fun clause(onchain: OnchainBalance): Pair<String, Boolean>? {
        val m = onchain.maturing ?: return null
        val blocks = m.blocksUntilFirst ?: return null
        return Format.maturityWhen(blocks) to (m.lastSpendableHeight > m.firstSpendableHeight)
    }

    /** The line on the on-chain balance, or null with nothing maturing. */
    fun balanceLine(onchain: OnchainBalance?, unit: AmountUnit): String? {
        if (onchain == null || onchain.immatureSat <= 0) return null
        val amount = Format.amountWithUnit(onchain.immatureSat, unit)
        val c = clause(onchain)
        return when {
            c == null -> text(R.string.maturity_not_in_balance, amount, english = "Not in your balance yet: $amount from mining, still maturing")
            c.second -> text(R.string.maturity_not_in_balance_first, amount, c.first, english = "Not in your balance yet: $amount from mining, the first spendable ${c.first}")
            else -> text(R.string.maturity_not_in_balance_when, amount, c.first, english = "Not in your balance yet: $amount from mining, spendable ${c.first}")
        }
    }

    /** The line where a send leaves them out, or null with nothing maturing. */
    fun sendLine(onchain: OnchainBalance?, unit: AmountUnit): String? {
        if (onchain == null || onchain.immatureSat <= 0) return null
        val amount = Format.amountWithUnit(onchain.immatureSat, unit)
        val c = clause(onchain)
        return when {
            c == null -> text(R.string.maturity_still, amount, english = "Still maturing: $amount from mining, not included.")
            c.second -> text(R.string.maturity_still_first, amount, c.first, english = "Still maturing: $amount from mining, not included (the first spendable ${c.first}).")
            else -> text(R.string.maturity_still_when, amount, c.first, english = "Still maturing: $amount from mining, not included (spendable ${c.first}).")
        }
    }

    /** A maturing reward's status pill in the activity list, or null for any other item. */
    fun status(item: ActivityItem): String? =
        if (item.maturing) text(R.string.activity_status_maturing, english = "Maturing") else null

    /**
     * The line under a maturing reward, in place of when it arrived (which
     * its details keep): "Spendable in about 16 hours". Null for any other
     * item, or when the node can't tell.
     */
    fun whenLine(item: ActivityItem): String? {
        if (!item.maturing) return null
        val blocks = item.blocksUntilSpendable ?: return null
        val wait = Format.maturityWhen(blocks)
        return text(R.string.activity_spendable_when, wait, english = "Spendable $wait")
    }
}
