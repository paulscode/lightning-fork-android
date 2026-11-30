package com.paulscode.lightningfork

import com.paulscode.lightningfork.net.ApiJson
import com.paulscode.lightningfork.net.BitcoinInvoiceQuote
import com.paulscode.lightningfork.net.BootstrapResponse
import com.paulscode.lightningfork.net.PaymentTarget
import com.paulscode.lightningfork.ui.send.FirmPriceStep
import com.paulscode.lightningfork.ui.send.RequoteOutcome
import com.paulscode.lightningfork.ui.send.SendRules
import com.paulscode.lightningfork.ui.send.SendUi
import com.paulscode.lightningfork.ui.text.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A SHA256 invoice that lives a minute: its firm price asked for as soon as
 * it is read, paid as quoted, asked anew once when it ran out, and an
 * invoice too near its end said plainly.
 */
class FirmPriceTest {
    private val shop = ApiJson.decodeFromString(
        PaymentTarget.serializer(),
        """{"kind":"bitcoin-invoice","request":"lnbc1500n1pshop","amountSat":150,"amountEditable":false,"description":"A burger","paymentHash":"9f","createdAt":1790912000,"expiresAt":1790912060,"expired":false,"secondsLeft":45,"ours":false,"payable":true,"message":null,"estimate":{"incomingSat":30919,"feeSat":307,"maxIncomingSat":31074,"routingFeeLimitSat":310,"rate":0.0049,"spread":0.01,"minSat":100,"maxSat":500000,"serviceLabel":"Example service","open":true}}""",
    )

    private val quote = ApiJson.decodeFromString(
        BitcoinInvoiceQuote.serializer(),
        """{"source":"service","incomingSat":30950,"feeSat":310,"maxIncomingSat":30950,"routingFeeLimitSat":310,"expiresAt":1790912050,"secondsLeft":35,"minSecondsLeft":10,"invoiceExpiresAt":1790912060,"invoiceSecondsLeft":45,"serviceLabel":"Example service","reference":{"rate":0.004875,"premium":0.0058,"premiumAllowed":0.0638,"serviceWidening":0,"withinLimit":true,"source":"NonKYC"}}""",
    )

    private fun boot(vararg features: String) = ApiJson.decodeFromString(
        BootstrapResponse.serializer(),
        """{"serverId":"s","apiVersion":1,"node":{"alias":"lf"},"features":[${features.joinToString(",") { "\"$it\"" }}]}""",
    )

    @Test fun the_wire() {
        assertEquals(45L, shop.secondsLeft)
        assertEquals(30_950L, quote.maxIncomingSat)
        assertEquals(35L, quote.secondsLeft)
        assertEquals(10L, quote.minSecondsLeft)
        assertEquals(45L, quote.invoiceSecondsLeft)
        assertEquals(310L, quote.feeSat)
        assertEquals("NonKYC", quote.reference!!.source)
        assertFalse(quote.fromOwnBridge)
        val own = ApiJson.decodeFromString(BitcoinInvoiceQuote.serializer(), """{"source":"own_bridge","maxIncomingSat":0,"invoiceExpiresAt":1,"invoiceSecondsLeft":45}""")
        assertTrue(own.fromOwnBridge)
        // From a dashboard too old to say.
        val old = ApiJson.decodeFromString(PaymentTarget.serializer(), """{"kind":"bitcoin-invoice","request":"lnbc1","amountSat":150,"amountEditable":false}""")
        assertNull(old.secondsLeft)
    }

    @Test fun asked_for_only_where_the_dashboard_gives_one() {
        assertTrue(boot("bitcoin-invoice", "bitcoin-invoice-quote").quotesSha256Invoices)
        assertFalse(boot("bitcoin-invoice").quotesSha256Invoices)
        assertTrue(SendRules.wantsFirmPrice(shop, boot("bitcoin-invoice", "bitcoin-invoice-quote")))
        // A dashboard that says it has none is not asked.
        assertFalse(SendRules.wantsFirmPrice(shop, boot("bitcoin-invoice")))
        // One not heard from yet is: one without it answers 404.
        assertTrue(SendRules.wantsFirmPrice(shop, null))
        // Nothing to price: not payable, no estimate, the node's own bridge,
        // or not a SHA256 invoice.
        val all = boot("bitcoin-invoice", "bitcoin-invoice-quote")
        assertFalse(SendRules.wantsFirmPrice(shop.copy(payable = false, message = "closed"), all))
        assertFalse(SendRules.wantsFirmPrice(shop.copy(estimate = null), all))
        assertFalse(SendRules.wantsFirmPrice(shop.copy(estimate = shop.estimate!!.copy(source = "own_bridge")), all))
        assertFalse(SendRules.wantsFirmPrice(shop.copy(kind = "bolt11"), all))
    }

    @Test fun the_firm_price_is_what_is_shown_and_paid() {
        val s = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 35_000)
        assertEquals(30_950L + 310L, s.amountSat)
        val p = SendRules.pendingFor(s, "req-12345678", 5)!!
        assertEquals(30_950L, p.bitcoinInvoice!!.maxIncomingSat)
        assertEquals(30_950L + 310L, p.amountSat)
        // Without one, the estimate's ceiling, as before.
        assertEquals(31_074L, SendRules.pendingFor(SendUi(target = shop), "req-12345678", 5)!!.bitcoinInvoice!!.maxIncomingSat)
    }

    @Test fun its_time_is_counted_from_when_it_was_asked() {
        // Sent at 1000 ms, answered with 35 s left: held until 36 000 ms on
        // this phone, whatever its clock says the time is.
        assertEquals(36_000L, SendRules.deadlineMs(1_000, 35))
        assertNull(SendRules.deadlineMs(1_000, null))
        val s = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000)
        // Paid as it is while the node's ten seconds are left, and five
        // more for the payment to reach it over Tor.
        assertEquals(5L, SendRules.PAY_ALLOWANCE_S)
        assertTrue(SendRules.firmPriceHolds(s, 21_000))
        assertFalse(SendRules.firmPriceHolds(s, 21_001))
        assertEquals(20L, SendRules.firmSecondsLeft(s, 1_000))
        assertEquals(0L, SendRules.firmSecondsLeft(s, 25_000))
        assertFalse(SendRules.firmPriceHolds(SendUi(target = shop), 0))
        assertNull(SendRules.firmSecondsLeft(SendUi(target = shop), 0))
    }

    @Test fun pressing_pay_pays_a_price_that_holds_and_asks_anew_once() {
        val s = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000)
        assertEquals(FirmPriceStep.Pay, SendRules.firmPriceStep(s, 21_000, requoted = false))
        assertEquals(FirmPriceStep.Requote, SendRules.firmPriceStep(s, 21_001, requoted = false))
        // A new price that does not hold either is not paid.
        assertEquals(FirmPriceStep.TooSoon, SendRules.firmPriceStep(s, 21_001, requoted = true))
        assertEquals(FirmPriceStep.Pay, SendRules.firmPriceStep(s, 21_000, requoted = true))
        // Without a firm price, the estimate is paid as before.
        assertEquals(FirmPriceStep.Pay, SendRules.firmPriceStep(SendUi(target = shop), 99_000, requoted = false))
    }

    @Test fun a_new_price_is_not_asked_for_when_the_invoice_would_be_too_near_its_end() {
        // The price held lapses at the service at 41 000 ms (36 000 and its
        // five seconds' margin); the service quotes an invoice with 20 s left.
        val held = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000)
        assertEquals(41_000L, SendRules.firmPriceLapsesAtMs(held))
        val long = held.copy(invoiceDeadlineMs = 61_000)
        assertTrue(SendRules.canGetNewPrice(long, 22_000))
        assertEquals(FirmPriceStep.Requote, SendRules.firmPriceStep(long, 22_000, requoted = false))
        val short = held.copy(invoiceDeadlineMs = 60_999)
        assertFalse(SendRules.canGetNewPrice(short, 22_000))
        assertEquals(FirmPriceStep.TooSoon, SendRules.firmPriceStep(short, 22_000, requoted = false))
        // Long lapsed: counted from now.
        assertTrue(SendRules.canGetNewPrice(long.copy(invoiceDeadlineMs = 120_000), 100_000))
        assertFalse(SendRules.canGetNewPrice(long.copy(invoiceDeadlineMs = 119_999), 100_000))
        // Without the invoice's time from the node, the service decides.
        assertTrue(SendRules.canGetNewPrice(held, 22_000))
    }

    @Test fun the_price_held_given_again_is_not_a_new_one() {
        // The node gives its request again while it has ten seconds by its
        // count, with less time left: the same price, not a new one.
        assertTrue(SendRules.sameQuote(quote, quote.copy(secondsLeft = 12)))
        assertFalse(SendRules.sameQuote(quote, quote.copy(expiresAt = quote.expiresAt + 60, secondsLeft = 60)))
    }

    @Test fun too_near_its_end_takes_the_price_away_and_stops_the_button() {
        val s = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000, invoiceDeadlineMs = 50_000).expiresTooSoon()
        assertNull(s.firmPrice)
        assertNull(s.firmDeadlineMs)
        assertEquals(SendRules.EXPIRES_SOON, s.quoteRefusalCode)
        assertEquals(UiText.of(R.string.send_expires_too_soon), s.quoteRefusal)
        assertEquals(UiText.of(R.string.send_blocker_expires_soon), s.bitcoinInvoiceBlocker)
    }

    @Test fun a_new_price_after_one_ran_out_is_paid_at_once_only_if_no_dearer() {
        assertTrue(SendRules.takesNewPrice(quote, quote))
        assertTrue(SendRules.takesNewPrice(quote, quote.copy(maxIncomingSat = 30_900, incomingSat = 30_900)))
        assertFalse(SendRules.takesNewPrice(quote, quote.copy(maxIncomingSat = 30_951, incomingSat = 30_951)))
        assertFalse(SendRules.takesNewPrice(quote, quote.copy(routingFeeLimitSat = 311)))
    }

    @Test fun the_invoice_expires_by_the_time_the_node_said_it_had() {
        // The phone's clock is a minute behind: by its own reading of the
        // expiry the invoice has 105 s left at 1790912015, by the node's
        // 45 s counted from the decode, sent at 1 000 000 ms.
        val s = SendUi(target = shop, invoiceDeadlineMs = SendRules.deadlineMs(1_000_000, 45))
        assertFalse(SendRules.expired(s, 1_044_999))
        assertTrue(SendRules.expired(s, 1_045_000))
        // Without the node's word, by its expiry, as before.
        assertFalse(SendRules.expired(SendUi(target = shop), 1_790_912_059_000))
        assertTrue(SendRules.expired(SendUi(target = shop), 1_790_912_060_000))
    }

    @Test fun waiting_for_the_price_and_its_refusals() {
        assertEquals(UiText.of(R.string.send_getting_price), SendUi(target = shop, quoting = true).bitcoinInvoiceBlocker)
        // A refusal trying again can't change stops it here.
        val soon = SendUi(target = shop, quoteRefusalCode = "expires_soon", quoteRefusal = SendRules.refusalText("expires_soon"))
        assertEquals(UiText.of(R.string.send_blocker_expires_soon), soon.bitcoinInvoiceBlocker)
        // Any other leaves the estimate to pay, which asks the service again.
        assertNull(SendUi(target = shop, quoteRefusalCode = "unreachable").bitcoinInvoiceBlocker)
        assertNull(SendUi(target = shop, quoteRefusalCode = "rate").bitcoinInvoiceBlocker)
        assertNull(SendUi(target = shop, firmPrice = quote).bitcoinInvoiceBlocker)
        // A new request starts without any of it.
        val fresh = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 1, quoting = true, quoteRefusalCode = "rate", quoteRefusal = UiText.raw("x")).withoutFirmPrice()
        assertNull(fresh.firmPrice)
        assertNull(fresh.firmDeadlineMs)
        assertFalse(fresh.quoting)
        assertNull(fresh.quoteRefusalCode)
        assertNull(fresh.quoteRefusal)
    }

    @Test fun too_near_its_end_says_to_ask_for_a_new_invoice() {
        assertEquals(UiText.of(R.string.send_expires_too_soon), SendRules.refusalText("expires_soon"))
        assertEquals(UiText.of(R.string.send_blocker_expires_soon), SendRules.blockerLabel("expires_soon"))
        assertFalse("only a new invoice can be paid", SendRules.retryable("expires_soon"))
        assertNull("the node's own sentence for the rest", SendRules.refusalText("rate"))
        // What it says, as Android reads it.
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings_send.xml"))
        val nodes = doc.getElementsByTagName("string")
        val text = (0 until nodes.length).map { nodes.item(it) }
            .single { it.attributes.getNamedItem("name").nodeValue == "send_expires_too_soon" }.textContent
        assertEquals("This invoice expires too soon to pay through the service. Ask for a new invoice and pay it right away.", text)
    }

    @Test fun a_press_that_ends_without_paying_says_why() {
        assertEquals(UiText.of(R.string.send_price_still_held), SendRules.requoteNotice(RequoteOutcome.SameAgain))
        assertEquals(UiText.of(R.string.send_new_price_unreachable), SendRules.requoteNotice(RequoteOutcome.Unreachable))
    }

    @Test fun refused_as_too_soon_when_paying_the_review_stays_stopped() {
        val s = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000).afterPayRefused("expires_soon")
        assertNull(s.firmPrice)
        assertEquals(UiText.of(R.string.send_blocker_expires_soon), s.bitcoinInvoiceBlocker)
        // Any other refusal leaves the review as it was.
        val other = SendUi(target = shop, firmPrice = quote, firmDeadlineMs = 36_000).afterPayRefused("returned")
        assertEquals(quote, other.firmPrice)
        assertNull(other.bitcoinInvoiceBlocker)
    }
}
