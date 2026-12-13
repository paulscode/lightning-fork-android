package com.paulscode.lightningfork.ui.activity

import com.paulscode.lightningfork.R
import com.paulscode.lightningfork.net.ActivityItem
import com.paulscode.lightningfork.ui.text.UiText
import com.paulscode.lightningfork.util.Maturity

/** How a status reads: on its way, did not go through, or came back (nothing lost). */
enum class StatusTone { Waiting, Failed, Returned }

/** What an activity item says in the list, apart from the screen. */
object ActivityLabels {
    fun isBitcoinInvoice(item: ActivityItem): Boolean = item.bitcoinInvoice != null

    fun title(item: ActivityItem): UiText {
        val incoming = item.direction == "in"
        // A SHA256 invoice reads as what it was for, when it says.
        item.bitcoinInvoice?.let { inv ->
            val about = inv.description.ifBlank { item.description }
            return if (about.isNotBlank()) UiText.raw(about) else UiText.of(R.string.activity_sha256_invoice)
        }
        if (item.description.isNotBlank()) return UiText.raw(item.description)
        return UiText.of(
            when {
                incoming && item.kind == "onchain" -> R.string.activity_received_onchain
                incoming -> R.string.activity_received
                item.kind == "onchain" -> R.string.activity_sent_onchain
                else -> R.string.activity_sent
            },
        )
    }

    /** The status pill, or null for one that is done. */
    fun status(item: ActivityItem): Pair<UiText, StatusTone>? {
        item.bitcoinInvoice?.let {
            return when (it.state) {
                "pending" -> UiText.of(R.string.activity_status_on_its_way) to StatusTone.Waiting
                "returned" -> UiText.of(R.string.activity_status_returned) to StatusTone.Returned
                // From the node's own bridge: not paid, nothing spent here.
                "failed" -> UiText.of(R.string.activity_status_failed) to StatusTone.Failed
                else -> null
            }
        }
        // A mined coin, confirmed but not spendable yet.
        Maturity.status(item)?.let { return UiText.raw(it) to StatusTone.Waiting }
        return when (item.status) {
            "pending" -> UiText.of(if (item.kind == "onchain") R.string.activity_status_confirming else R.string.activity_status_pending) to StatusTone.Waiting
            "failed" -> UiText.of(R.string.activity_status_failed) to StatusTone.Failed
            else -> null
        }
    }

    /** The line under a SHA256 invoice's title: what it is, and through whom. */
    fun subtitle(item: ActivityItem): UiText? {
        val inv = item.bitcoinInvoice ?: return null
        return if (inv.serviceLabel.isNotBlank()) UiText.of(R.string.activity_sha256_invoice_via, inv.serviceLabel) else UiText.of(R.string.activity_sha256_invoice)
    }

    /** Whether the list should look again on its own: a SHA256 invoice still on its way. */
    fun anyOnItsWay(items: List<ActivityItem>): Boolean = items.any { it.bitcoinInvoice?.state == "pending" }

    /** Nothing left this node: a failed payment, or a returned one. */
    /**
     * Whether a SHA256 invoice's payment paid it: only then is its amount
     * said as paid. One from a dashboard that gives no state is paid when
     * complete.
     */
    fun paidOnSha256(item: ActivityItem): Boolean {
        val inv = item.bitcoinInvoice ?: return false
        return inv.state == "paid" || (inv.state.isBlank() && item.status == "complete")
    }

    /** The line under a SHA256 invoice's amount: what it paid there, or what it was for. */
    fun sha256Amount(item: ActivityItem, amount: String): UiText =
        UiText.of(if (paidOnSha256(item)) R.string.activityscreen_paid else R.string.activityscreen_invoice_for, amount)

    /** The label of the SHA256 invoice's amount in its details. */
    fun sha256AmountLabel(item: ActivityItem): UiText =
        UiText.of(if (paidOnSha256(item)) R.string.activityscreen_paid_on_sha256 else R.string.activityscreen_invoice_amount_sha256)

    fun didNotMove(item: ActivityItem): Boolean =
        item.status == "failed" || item.bitcoinInvoice?.state == "returned"
}
