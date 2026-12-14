/**
 * <PRE>
 *
 * Copyright Tony Bringardner 2026 <A href="http://bringardner.com/tony">Tony Bringardner</A>
 *
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *
 *
 *	@author Tony Bringardner
 *
 *
 */

package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.server.Stage3RecoveryTest.TestClock;

/**
 * Stage 5, R1 (decisions D100, D103): the nickname and channel delays are kept in bounded caches whose size is the node's
 * {@code reservationLimit} setting. These tests use a node and a clock only: no server, no sockets.
 */
class ReservationLimitTest {

	private static IrcNode node(String limit, TestClock clock) throws IOException {
		Properties p = new Properties();
		p.setProperty(IrcNode.PROPERTY_NAME, "irc.example.net");
		p.setProperty(IrcNode.PROPERTY_NICK_DELAY, "60");
		p.setProperty(IrcNode.PROPERTY_CHANNEL_DELAY, "60");
		p.setProperty(IrcNode.PROPERTY_SAFE_LOOK_AHEAD, "3600");
		if( limit != null ) {
			p.setProperty(IrcNode.PROPERTY_RESERVATION_LIMIT, limit);
		}
		IrcNode n = new IrcNode(p);
		n.setClock(clock);
		return n;
	}

	@Test
	void theDefaultLimitIs10000AndTheSettingIsKnown() throws IOException {
		IrcNode n = node(null, new TestClock());
		assertEquals(IrcNode.DEFAULT_RESERVATION_LIMIT, n.getReservationLimit());
		assertEquals(10_000, n.getReservationLimit());
		assertTrue(n.getUnknownSettings().isEmpty(), "the delay settings are known names: "+n.getUnknownSettings());
		assertEquals(250, node("250", new TestClock()).getReservationLimit());
		assertEquals(1, node("0", new TestClock()).getReservationLimit(), "a limit below 1 is raised to 1");
	}

	@Test
	void aNicknameIsKeptForTheDelayAndThenFree() throws IOException {
		TestClock clock = new TestClock();
		IrcNode n = node(null, clock);
		n.reserveNick("Carl");
		assertTrue(n.isReserved("carl"), "case mapping applies");
		clock.advance(59);
		assertTrue(n.isReserved("CARL"));
		clock.advance(2);
		assertFalse(n.isReserved("carl"));
	}

	@Test
	void aFullCacheDropsTheLeastRecentlyUsedNickname() throws IOException {
		IrcNode n = node("2", new TestClock());
		n.reserveNick("a");
		n.reserveNick("b");
		n.reserveNick("c");
		assertFalse(n.isReserved("a"), "the oldest reservation went, its delay ended early");
		assertTrue(n.isReserved("b"));
		assertTrue(n.isReserved("c"));
	}

	@Test
	void aReadKeepsAReservationFromBeingTheOneDropped() throws IOException {
		IrcNode n = node("2", new TestClock());
		n.reserveNick("a");
		n.reserveNick("b");
		assertTrue(n.isReserved("a"), "a read counts as a use");
		n.reserveNick("c");
		assertTrue(n.isReserved("a"));
		assertFalse(n.isReserved("b"));
	}

	@Test
	void releasingANicknameEndsItsDelay() throws IOException {
		IrcNode n = node(null, new TestClock());
		n.reserveNick("carl");
		n.releaseReserved("Carl");
		assertFalse(n.isReserved("carl"));
	}

	@Test
	void theChannelsAndTheNicknamesHaveTheirOwnRoom() throws IOException {
		IrcNode n = node("1", new TestClock());
		n.reserveNick("a");
		n.delayChannel("#a");
		n.delayChannel("#b");
		assertTrue(n.isReserved("a"), "channels do not take a nickname's place");
		assertFalse(n.isChannelDelayed("#a"));
		assertTrue(n.isChannelDelayed("#b"));
	}

	@Test
	void aChannelDelayEndsWithTheDelayOrWhenTheChannelIsBack() throws IOException {
		TestClock clock = new TestClock();
		IrcNode n = node(null, clock);
		n.delayChannel("#Room");
		assertTrue(n.isChannelDelayed("#room"));
		n.clearChannelDelay("#ROOM");
		assertFalse(n.isChannelDelayed("#room"));
		n.delayChannel("#room");
		clock.advance(61);
		assertFalse(n.isChannelDelayed("#room"));
	}

	@Test
	void aSafeNameIsHeldForTheLookAheadWhenThatIsLonger() throws IOException {
		TestClock clock = new TestClock();
		IrcNode n = node(null, clock);
		n.delaySafeName("ABCDE");
		clock.advance(61);
		assertTrue(n.isSafeNameDelayed("abcde"), "the look-ahead (1h) is longer than the channel delay (60s)");
		clock.advance(3600);
		assertFalse(n.isSafeNameDelayed("abcde"));
	}

	@Test
	void withTheDelaysOffNothingIsKept() throws IOException {
		Properties p = new Properties();
		p.setProperty(IrcNode.PROPERTY_NAME, "irc.example.net");
		IrcNode n = new IrcNode(p);
		n.reserveNick("a");
		n.delayChannel("#a");
		n.delaySafeName("ABCDE");
		assertFalse(n.isReserved("a"));
		assertFalse(n.isChannelDelayed("#a"));
		assertFalse(n.isSafeNameDelayed("ABCDE"));
	}
}
