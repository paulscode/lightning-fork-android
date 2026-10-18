package com.paulscode.lightningfork.ui.send

import com.paulscode.lightningfork.R
import com.paulscode.lightningfork.net.ApiException
import com.paulscode.lightningfork.net.BitcoinInvoicePayRequest
import com.paulscode.lightningfork.net.BitcoinInvoiceQuote
import com.paulscode.lightningfork.net.BootstrapResponse
import com.paulscode.lightningfork.net.OnchainSendRequest
import com.paulscode.lightningfork.net.PayRequest
import com.paulscode.lightningfork.net.PaymentTarget
import com.paulscode.lightningfork.net.PendingSend
import com.paulscode.lightningfork.ui.text.UiText

/** A new price asked for on pressing pay, that did not come. */
enum class RequoteOutcome { SameAgain, Unreachable }

/** What pressing pay does with a SHA256 invoice's firm price. */
enum class FirmPriceStep {
    /** Pay it: it holds, or there is none (the estimate is paid). */
    Pay,
    /** Ask for a new one first. */
    Requote,
    /** A new one was just asked for and does not hold either. */
    TooSoon,
}

/** What a send goes out as, and how the node's answer is read: the screen's rules, apart from the screen. */
object SendRules {
    /**
     * The send [s] describes, under [requestId], as it is kept on the phone
     * until its outcome is known; null when it can't be sent as it stands.
     */
    fun pendingFor(s: SendUi, requestId: String, nowMs: Long): PendingSend? {
        val t = s.active ?: return null
        val amount = s.amountSat ?: return null
        return when {
            t.kind == "onchain" -> PendingSend(
                onchain = OnchainSendRequest(
                    address = t.address ?: t.request,
                    amountSat = if (s.sendAll) null else amount,
                    sendAll = s.sendAll,
                    satPerVbyte = s.satPerVbyte ?: return null,
                    requestId = requestId,
                ),
                amountSat = amount,
                feeSat = s.estimate?.feeSat ?: 0,
                startedAtMs = nowMs,
            )
            // The node holds the payment to the service's ceiling (its firm
            // price, when there is one); kept on the phone is the most it can
            // cost, as the review showed it (that ceiling and the routing to
            // the service).
            t.isBitcoinInvoice -> {
                val est = t.estimate ?: return null
                val firm = s.firmPrice
                val ceiling = firm?.maxIncomingSat ?: est.maxIncomingSat
                val routing = firm?.routingFeeLimitSat ?: est.routingFeeLimitSat
                PendingSend(
                    bitcoinInvoice = BitcoinInvoicePayRequest(
                        request = t.request,
                        maxIncomingSat = ceiling,
                        requestId = requestId,
                    ),
                    amountSat = ceiling + routing,
                    bitcoinAmountSat = t.amountSat,
                    fromOwnBridge = est.fromOwnBridge,
                    startedAtMs = nowMs,
                )
            }
            else -> PendingSend(
                pay = PayRequest(
                    request = t.request,
                    amountSat = if (t.amountEditable) amount else null,
                    payerNote = s.payerNote.takeIf { it.isNotBlank() && t.kind == "offer" },
                    requestId = requestId,
                ),
                amountSat = amount,
                startedAtMs = nowMs,
            )
        }
    }

    /**
     * Whether [pending] is too old to ask about: an on-chain or Lightning
     * send the node may never have got, which asked about after the node has
     * forgotten the request (a day) would be sent then. A SHA256 invoice is
     * never paid anew by asking, so it can always be asked about.
     */
    fun tooOldToCheck(pending: PendingSend, nowMs: Long): Boolean =
        pending.bitcoinInvoice == null && pending.startedAtMs > 0 && nowMs - pending.startedAtMs > 24 * 3600_000L

    /** [pending]'s Bitcoin invoice payment as it goes out: a re-ask says so. */
    fun bitcoinInvoiceRequest(pending: PendingSend, again: Boolean): BitcoinInvoicePayRequest? =
        pending.bitcoinInvoice?.let { if (again) it.copy(resume = true) else it }

    /**
     * Whether [e] settles the send: the node's refusal, after which nothing
     * moved and a new attempt is a new payment. Otherwise the money may have
     * moved, and the send is asked about again under the same id.
     *
     * Paying a Bitcoin invoice, every refusal with a code is the node's word
     * that nothing was paid, on a re-ask too; an answer marked uncertain
     * never settles it.
     */
    fun settles(e: ApiException, again: Boolean, bitcoinInvoice: Boolean = false): Boolean {
        if (bitcoinInvoice) {
            if (e.uncertain) return false
            if (e.code != null) return true
        }
        return if (again) definiteOnRecheck(e.status) else definite(e.status)
    }

    /**
     * A Bitcoin invoice whose payment the service still holds: it goes on,
     * and is asked about again, calmly.
     */
    fun onItsWay(e: ApiException, bitcoinInvoice: Boolean): Boolean =
        bitcoinInvoice && e.uncertain && e.code == ON_ITS_WAY

    /**
     * The node's own refusal, as opposed to an error on the way. 503 is the
     * node saying LND is not answering, before anything was sent; 502 and 504
     * are a cut-off.
     */
    fun definite(status: Int) =
        (status in 400..499 && status != 408 && status != 425 && status != 429) || status == 503

    fun definiteOnRecheck(status: Int) =
        status in 400..499 && status !in setOf(401, 403, 408, 422, 425, 429)

    /**
     * Whether trying again can help after the refusal [code] paying a SHA256
     * invoice: not when it is paid already, the service is not behaving, or
     * something must change in the dashboard first.
     */
    fun retryable(code: String?): Boolean = code !in NOT_RETRYABLE

    /**
     * Whether [t] is a SHA256 invoice the node's own bridge pays: nothing of
     * this wallet is spent, so no amount or balance here is checked.
     */
    fun paysFromOwnBridge(t: PaymentTarget): Boolean =
        t.isBitcoinInvoice && t.estimate?.fromOwnBridge == true

    /**
     * Whether to ask for a firm price for [t] as soon as it is read: a SHA256
     * invoice the service would pay, from a dashboard that gives one (or one
     * not heard from yet: one that does not answers 404, and the estimate
     * stands).
     */
    fun wantsFirmPrice(t: PaymentTarget, dashboard: BootstrapResponse?): Boolean =
        t.isBitcoinInvoice && t.payable && t.estimate != null && !t.estimate.fromOwnBridge &&
            (dashboard == null || dashboard.quotesSha256Invoices)

    /**
     * When [secondsLeft], as the node counted it, runs out on the phone's
     * clock: from when the question was sent, so never later than by the
     * node's, whatever the two clocks say.
     */
    fun deadlineMs(sentAtMs: Long, secondsLeft: Long?): Long? = secondsLeft?.let { sentAtMs + it * 1000 }

    /**
     * Whether [s]'s firm price can still be paid as it is: the node pays the
     * service's request only with [BitcoinInvoiceQuote.minSecondsLeft] of it
     * left. Past that a new price is asked for first.
     */
    fun firmPriceHolds(s: SendUi, nowMs: Long): Boolean {
        val firm = s.firmPrice ?: return false
        val deadline = s.firmDeadlineMs ?: return false
        return deadline - nowMs >= (firm.minSecondsLeft + PAY_ALLOWANCE_S) * 1000
    }

    /** The seconds [s]'s firm price can still be paid in, or null without one. */
    fun firmSecondsLeft(s: SendUi, nowMs: Long): Long? {
        val firm = s.firmPrice ?: return null
        val deadline = s.firmDeadlineMs ?: return null
        return ((deadline - (firm.minSecondsLeft + PAY_ALLOWANCE_S) * 1000 - nowMs) / 1000).coerceAtLeast(0)
    }

    /**
     * What pressing pay does with [s]'s firm price: pays it while it holds;
     * else asks for a new one, once ([requoted]: already asked on this
     * press), after which one that does not hold either is not paid. Not
     * asked for at all when the invoice would be too near its end by then
     * (see [canGetNewPrice]).
     */
    fun firmPriceStep(s: SendUi, nowMs: Long, requoted: Boolean): FirmPriceStep {
        val t = s.active
        if (t == null || !t.isBitcoinInvoice || s.firmPrice == null || firmPriceHolds(s, nowMs)) return FirmPriceStep.Pay
        if (requoted || !canGetNewPrice(s, nowMs)) return FirmPriceStep.TooSoon
        return FirmPriceStep.Requote
    }

    /**
     * When the service lets go of [s]'s firm price, on the phone's clock: it
     * turns down a new one for the same invoice until then.
     */
    fun firmPriceLapsesAtMs(s: SendUi): Long? = s.firmDeadlineMs?.let { it + QUOTE_END_S * 1000 }

    /**
     * Whether a new price can still be had for [s]'s invoice: one can be
     * asked for once the service has let go of the one held, and the service
     * quotes only an invoice with [SERVICE_FLOOR_S] left.
     */
    fun canGetNewPrice(s: SendUi, nowMs: Long): Boolean {
        val invoice = s.invoiceDeadlineMs ?: return true
        val lapse = maxOf(firmPriceLapsesAtMs(s) ?: nowMs, nowMs)
        return invoice - lapse >= SERVICE_FLOOR_S * 1000
    }

    /**
     * Whether [fresh], the answer to asking for a new price, is the one
     * already held: the node gives the same request again while it has time
     * left by its own count.
     */
    fun sameQuote(held: BitcoinInvoiceQuote, fresh: BitcoinInvoiceQuote): Boolean = held.expiresAt == fresh.expiresAt

    /**
     * Whether a new firm price, asked for when the user pressed pay after the
     * last ran out, is paid at once: only when it costs no more than the one
     * they agreed to. Otherwise it is shown for them to agree to.
     */
    fun takesNewPrice(agreed: BitcoinInvoiceQuote, fresh: BitcoinInvoiceQuote): Boolean =
        fresh.maxIncomingSat + fresh.routingFeeLimitSat <= agreed.maxIncomingSat + agreed.routingFeeLimitSat

    /**
     * Whether what [s] is about to pay has expired by now: a SHA256 invoice by
     * the time it had left by the node's clock, when the node said; else by
     * its expiry on the phone's clock.
     */
    fun expired(s: SendUi, nowMs: Long): Boolean {
        val t = s.active ?: return false
        if (t.expired) return true
        val deadline = s.invoiceDeadlineMs.takeIf { t.isBitcoinInvoice }
        if (deadline != null) return deadline <= nowMs
        val expiresAt = t.expiresAt
        return expiresAt != null && expiresAt > 0 && expiresAt <= nowMs / 1000
    }

    /**
     * The app's own sentence for a refusal whose [code] it explains itself,
     * or null to show the node's: an older dashboard's words for these do
     * not say what to do.
     */
    fun refusalText(code: String?): UiText? = when (code) {
        EXPIRES_SOON -> UiText.of(R.string.send_expires_too_soon)
        else -> null
    }

    /**
     * Why pressing pay ended without paying, when a new price was asked for
     * and did not come: the same price again, or no answer.
     */
    fun requoteNotice(outcome: RequoteOutcome): UiText = UiText.of(
        when (outcome) {
            RequoteOutcome.SameAgain -> R.string.send_price_still_held
            RequoteOutcome.Unreachable -> R.string.send_new_price_unreachable
        },
    )

    /** A sentence on where to fix what [code] says, or null. */
    fun dashboardHint(code: String?): UiText? =
        if (code in FIXED_IN_DASHBOARD) UiText.of(R.string.send_hint_dashboard) else null

    /**
     * The button's word when the node says a SHA256 invoice can't be paid
     * now, by its reason's [code]; the sentence itself is on the screen.
     */
    fun blockerLabel(code: String?): UiText = UiText.of(
        when (code) {
            "no_service" -> R.string.send_blocker_no_service
            "no_amount" -> R.string.send_blocker_no_amount
            "expired" -> R.string.send_blocker_expired
            "too_small" -> R.string.send_blocker_too_small
            "too_large" -> R.string.send_blocker_too_large
            "rate" -> R.string.send_blocker_rate
            "reference_unavailable" -> R.string.send_blocker_no_market_rate
            "own_bridge_not_ready" -> R.string.send_blocker_own_bridge_not_ready
            "own_bridge_no_liquidity" -> R.string.send_blocker_own_bridge_no_liquidity
            EXPIRES_SOON -> R.string.send_blocker_expires_soon
            "unreachable", "unavailable", "internal", "invalid_response", "tor_required", "cert_mismatch", "not_authorized" ->
                R.string.send_blocker_service_unusable
            null -> R.string.send_blocker_cant_pay_now
            else -> R.string.send_blocker_service_not_paying
        },
    )

    private val NOT_RETRYABLE = setOf(
        "already_paid", "needs_operator", "invalid_hold_invoice", "hold_too_long",
        "no_service", "no_amount", "not_bitcoin_invoice", "tor_required", "cert_mismatch",
        "not_authorized", "wrong_node", "unsupported_version",
        // Only a new invoice can be paid.
        EXPIRES_SOON,
    )
    private val FIXED_IN_DASHBOARD = setOf("no_service", "own_bridge_no_liquidity", "tor_required", "cert_mismatch", "not_authorized", "rate", "wrong_node", "unsupported_version")

    /** The service asks more than the user agreed to: show the new price. */
    const val PRICE_CHANGED = "price_changed"

    /** The service paid the SHA256 invoice and did not collect: the operator's to resolve. */
    const val NEEDS_OPERATOR = "needs_operator"

    /** The node knows the payment is under way, not merely unsure. */
    const val ON_ITS_WAY = "on_its_way"

    /**
     * Seconds beyond the node's own minimum a firm price must have left when
     * pay is pressed: the time the payment may take to reach the node, over
     * Tor.
     */
    const val PAY_ALLOWANCE_S = 5L

    /**
     * How long after its time runs out the service may still hold a price
     * (the dashboard's own margin for it): a new one is asked for after.
     */
    const val QUOTE_END_S = 5L

    /**
     * The least time an invoice must have left for the service to quote it:
     * a bridge's default. A bridge set higher says so itself (expires_soon).
     */
    const val SERVICE_FLOOR_S = 20L

    /** The service can't pay an invoice with this little time left: ask for a new one. */
    const val EXPIRES_SOON = "expires_soon"

    /** The service still holds an earlier price for the invoice; `retryAfterSeconds` says how long. */
    const val IN_PROGRESS = "in_progress"

    /** Paid already, by this node or not: nothing to try again. */
    const val ALREADY_PAID = "already_paid"
}
