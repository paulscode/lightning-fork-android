package com.paulscode.lightningfork

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Leaving Send: the screen is still drawn while it slides away, and must
 * neither get a new view model nor have its link paid or asked about again.
 */
class NavigatorTest {
    class Probe : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private fun probe(entry: Entry): Probe =
        ViewModelProvider(entry, viewModelFactory { initializer { Probe() } })[Probe::class.java]

    @Test fun a_link_to_pay_is_given_once() {
        val e = Entry(Dest.Send(prefill = "lightning:lnbc1"))
        assertEquals("lightning:lnbc1", e.takeSend().prefill)
        assertNull("a view model made again starts empty", e.takeSend().prefill)
        val r = Entry(Dest.Send(resume = true))
        assertTrue(r.takeSend().resume)
        assertFalse(r.takeSend().resume)
    }

    @Test fun a_screen_keeps_its_view_model_until_it_has_left() {
        val nav = Navigator()
        nav.push(Dest.Send(prefill = "lightning:lnbc1"))
        val send = nav.stack.last()
        nav.shown(send)
        val vm = probe(send)
        assertTrue(nav.pop())
        // Still drawn, sliding away: the same view model, not a new one.
        assertFalse(vm.cleared)
        assertSame(vm, probe(send))
        nav.left(send)
        assertTrue(vm.cleared)
        // Home, still on the stack, is never ended by leaving the screen.
        val home = nav.stack.last()
        val homeVm = probe(home)
        nav.left(home)
        assertFalse(homeVm.cleared)
    }

    @Test fun going_home_ends_the_hidden_screens_at_once_and_the_shown_one_once_it_has_left() {
        val nav = Navigator()
        nav.push(Dest.Settings)
        val hidden = probe(nav.stack.last())
        nav.push(Dest.Send())
        val top = nav.stack.last()
        nav.shown(top)
        val shown = probe(top)
        nav.home()
        assertEquals(1, nav.stack.size)
        assertTrue(hidden.cleared)
        assertFalse(shown.cleared)
        nav.left(top)
        assertTrue(shown.cleared)
    }

    @Test fun going_home_with_nothing_on_display_ends_every_screen_at_once() {
        // A link arriving behind the lock screen: nothing is drawn.
        val nav = Navigator()
        nav.push(Dest.Send())
        val vm = probe(nav.stack.last())
        nav.home()
        assertTrue(vm.cleared)
    }

    @Test fun pairing_again_ends_a_send_left_on_the_stack() {
        // The removed-phone screen replaces the navigation: Send, still on
        // the stack, is no longer drawn; Pair again goes home, then unpairs.
        val nav = Navigator()
        nav.push(Dest.Send(resume = true))
        val send = nav.stack.last()
        nav.shown(send)
        val vm = probe(send)
        nav.left(send)
        assertFalse("still on the stack", vm.cleared)
        nav.home()
        assertTrue(vm.cleared)
    }

    @Test fun a_screen_taken_off_the_stack_stops_at_once_even_while_drawn() {
        val nav = Navigator()
        nav.push(Dest.Send())
        val send = nav.stack.last()
        nav.shown(send)
        var stopped = 0
        send.onLeave { stopped++ }
        nav.pop()
        assertEquals(1, stopped)
        // Hidden under the top one when going home, too.
        nav.push(Dest.Send())
        val under = nav.stack.last()
        under.onLeave { stopped++ }
        nav.push(Dest.Settings)
        nav.shown(nav.stack.last())
        nav.home()
        assertEquals(2, stopped)
        // Once only.
        under.leave()
        assertEquals(2, stopped)
    }
}
