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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 2 step (c): '!' safe channels and the channel creator (RFC 2811 sections 3.2, 4.1.1 and 5.2).
 */
class Stage2SafeChannelsTest extends ServerTestBase {

	private static List<IrcMessage> join(TestClient c, String channel) throws IOException {
		c.send("JOIN "+channel);
		return c.readUntil(m -> m.is("366") || m.is("403") || m.is("437") || m.is("474"));
	}

	private static boolean has(List<IrcMessage> got, String command) {
		return got.stream().anyMatch(m -> m.is(command));
	}

	private IrcServer startAt(long seconds) throws IOException {
		IrcNode node = new IrcNode(nodeSettings());
		node.setClock(Clock.fixed(Instant.ofEpochSecond(seconds), ZoneOffset.UTC));
		return start(node, new java.util.Properties());
	}

	/** RFC 2811 section 5.2.1: base ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890, A=0 through 0=35, five characters */
	@Test
	void theIdIsTheTimeInTheRfcsBase() {
		assertEquals("AAAAA", ChannelIds.of(0));
		assertEquals("AAAAB", ChannelIds.of(1));
		assertEquals("AAAAZ", ChannelIds.of(25));
		assertEquals("AAAA1", ChannelIds.of(26));
		assertEquals("AAAA9", ChannelIds.of(34));
		assertEquals("AAAA0", ChannelIds.of(35));
		assertEquals("AAABA", ChannelIds.of(36));
		assertEquals("00000", ChannelIds.of(ChannelIds.PERIOD-1));
		assertEquals("AAAAA", ChannelIds.of(ChannelIds.PERIOD));
		assertEquals(ChannelIds.of(1234), ChannelIds.of(1234+ChannelIds.PERIOD));
		// a real time: always five characters of the base
		String now = ChannelIds.of(System.currentTimeMillis()/1000);
		assertEquals(5, now.length());
		for (char c : now.toCharArray()) {
			assertTrue(ChannelIds.ALPHABET.indexOf(c) >= 0, now);
		}
	}

	@Test
	void doubleBangMakesASafeChannelAndItsCreator() throws IOException {
		IrcServer s = startAt(1000);
		TestClient alice = register(s, "alice");
		String id = ChannelIds.of(1000);
		List<IrcMessage> got = join(alice, "!!Room");
		assertEquals("!"+id+"Room", got.get(0).getParam(0));
		assertEquals("@alice", got.stream().filter(m -> m.is("353")).findFirst().get().getLastParam());
		IrcChannel ch = s.getNode().findChannel("!"+id+"Room");
		assertNotNull(ch);
		assertTrue(ch.isSafe());
		assertEquals("Room", ch.getShortName());
		assertEquals("alice", ch.getCreator().getNickname());
		assertTrue(ch.isOperator(ch.getCreator()));
		// MODE !chan O asks who the creator is (RFC 2812 3.2.3)
		alice.send("MODE !"+id+"Room O");
		assertEquals(List.of("alice", "!"+id+"Room", "alice"), alice.readCommand("325").getParams());
	}

	@Test
	void aSafeChannelIsJoinedByItsFullNameAndOnlyMadeByDoubleBang() throws IOException {
		IrcServer s = startAt(5000);
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		String full = "!"+ChannelIds.of(5000)+"Room";
		join(alice, "!!Room");
		// the short name in another case: bob is a member, not the creator (the ID must be upper case)
		assertFalse(has(join(bob, full.substring(0, 6)+"ROOM"), "403"));
		IrcChannel ch = s.getNode().findChannel(full);
		assertTrue(ch.isMember(s.getNode().findUser("bob")));
		assertFalse(ch.isOperator(s.getNode().findUser("bob")));
		assertEquals("alice", ch.getCreator().getNickname());
		// no such safe channel: only !! makes one
		assertTrue(has(join(bob, "!ABCDEnothere"), "403"));
		assertNull(s.getNode().findChannel("!ABCDEnothere"));
		// a bad short name, or none
		assertTrue(has(join(bob, "!!"), "403"));
		assertTrue(has(join(bob, "!!bad\u0007name"), "403"));
	}

	/** RFC 2811 sections 3.2 and 5.2.4: no new channel with the short name of one that exists (decision D66) */
	@Test
	void aShortNameInUseIsRefusedWith437() throws IOException {
		IrcServer s = startAt(7000);
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		join(alice, "!!Room");
		List<IrcMessage> got = join(bob, "!!ROOM");
		IrcMessage no = got.stream().filter(m -> m.is("437")).findFirst().get();
		assertEquals(List.of("bob", "!!ROOM", "Channel name is already in use"), no.getParams());
		assertEquals(1, s.getNode().getChannelCount());
		// another short name in the same second: a new channel with the same ID
		assertFalse(has(join(bob, "!!Other"), "437"));
		assertEquals(2, s.getNode().getChannelCount());
		// once the channel is empty it is gone, and the short name is free
		alice.send("PART !"+ChannelIds.of(7000)+"Room");
		alice.readCommand("PART");
		assertFalse(has(join(bob, "!!Room"), "437"));
	}

	/** RFC 2811 section 4.1.1: no user sets or clears O (decision D67) */
	@Test
	void noUserChangesTheCreator() throws IOException {
		IrcServer s = startAt(9000);
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		String full = "!"+ChannelIds.of(9000)+"Room";
		join(alice, "!!Room");
		join(bob, full);
		alice.readCommand("JOIN");
		for (TestClient c : new TestClient[] { alice, bob }) {
			for (String change : new String[] { "+O bob", "-O alice", "+O alice" }) {
				c.send("MODE "+full+" "+change);
				IrcMessage no = c.readCommand("482");
				assertEquals(List.of(c == alice ? "alice" : "bob", full, "Channel creator status can't be changed by users"), no.getParams(), change);
			}
		}
		assertEquals("alice", s.getNode().findChannel(full).getCreator().getNickname());
		// on a channel that is not a safe channel O is not a mode
		join(alice, "#c");
		alice.send("MODE #c +O alice");
		alice.readCommand("472");
		// the creator who leaves takes the status with them: nobody is "the creator" then
		alice.send("PART "+full);
		alice.readCommand("PART");
		bob.send("MODE "+full+" O");
		bob.send("PING sync");
		assertFalse(has(bob.readUntil(m -> m.is("PONG")), "325"));
	}

	@Test
	void safeChannelsAreInTheChannelTypesAndHaveNoDeprecatedForms() throws IOException {
		IrcServer s = startAt(11000);
		TestClient alice = new TestClient(s.getLocalPort());
		alice.send("NICK alice");
		alice.send("USER alice 0 * :alice");
		List<IrcMessage> got = alice.readUntil(m -> m.is("005") && m.toString().contains("CHANTYPES"));
		assertTrue(got.get(got.size()-1).toString().contains("CHANTYPES=#&+!"), got.get(got.size()-1).toString());
		alice.close();
	}
}
