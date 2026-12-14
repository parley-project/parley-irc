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
import java.time.ZoneId;
import java.util.Properties;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (c): the delays after a split, the nickname history and mode r (RFC 2811 3.1, 4.2.7, 5.1,
 * 5.2.5, RFC 2813 5.6, 5.7; decisions D85 to D87). The delays are settings that are off unless set.
 */
class Stage3RecoveryTest extends ServerTestBase {

	/** A clock the test moves */
	static class TestClock extends Clock {
		private volatile long millis = 1_000_000_000_000L;

		void advance(long seconds) {
			millis += seconds*1000;
		}

		@Override
		public ZoneId getZone() {
			return ZoneId.of("UTC");
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return Instant.ofEpochMilli(millis);
		}
	}

	private TestClient link(IrcServer s, String name, String password) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+password+" 0210 IRC|test");
		c.send("SERVER "+name+" 1 1 :A test server");
		c.readCommand("SERVER");
		return c;
	}

	private static void sync(TestClient c) throws IOException {
		c.send("PING sync");
		c.readCommand("PONG");
	}

	private static void await(BooleanSupplier condition) throws InterruptedException {
		for (int i = 0; i < 200 && !condition.getAsBoolean(); i++) {
			Thread.sleep(25);
		}
		assertTrue(condition.getAsBoolean(), "timed out");
	}

	private IrcServer start(String setting, String value, TestClock clock) throws IOException {
		Properties p = nodeSettings();
		if( setting != null ) {
			p.setProperty(setting, value);
		}
		IrcNode node = new IrcNode(p);
		node.setClock(clock);
		return start(node, new Properties());
	}

	@Test
	void aNicknameLostToASplitIsKeptForTheDelay() throws IOException, InterruptedException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_NICK_DELAY, "60", clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		TestClient alice = connect(s);
		alice.send("NICK carl");
		alice.readCommand("433");
		clock.advance(61);
		alice.send("NICK carl");
		alice.send("USER a 0 * :A");
		assertEquals("carl", alice.readCommand("001").getParam(0));
	}

	@Test
	void theNicknameIsTheirsAgainWhenTheyComeBack() throws IOException, InterruptedException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_NICK_DELAY, "60", clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		TestClient again = link(s, HUB_NAME, HUB_PASSWORD);
		again.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		sync(again);
		assertTrue(s.getNode().findUser("carl") instanceof RemoteUser);
	}

	@Test
	void aKilledNicknameIsKeptToo() throws IOException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_NICK_DELAY, "60", clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" KILL carl :gone");
		sync(hub);
		TestClient alice = connect(s);
		alice.send("NICK carl");
		alice.readCommand("433");
	}

	@Test
	void noDelayUnlessSet() throws IOException, InterruptedException {
		IrcServer s = start(null, null, new TestClock());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #chat :@carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		TestClient alice = register(s, "carl");
		alice.send("JOIN #chat");
		alice.readCommand("366");
	}

	@Test
	void aChannelThatLostItsOperatorToASplitIsUnavailable() throws IOException, InterruptedException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_CHANNEL_DELAY, "60", clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send("NICK dana 1 danau dana.example.org 1 + :Dana");
		hub.send(":"+HUB_NAME+" NJOIN #lost :@carl");
		hub.send(":"+HUB_NAME+" NJOIN #kept :dana");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findChannel("#lost") == null && s.getNode().findChannel("#kept") == null);
		TestClient alice = register(s, "alice");
		alice.send("JOIN #lost");
		alice.readCommand("437");
		// no operator was lost from this one
		alice.send("JOIN #kept");
		alice.readCommand("366");
		clock.advance(61);
		alice.send("JOIN #lost");
		alice.readCommand("366");
		assertTrue(s.getNode().findChannel("#lost").isOperator(s.getNode().findUser("alice")));
	}

	@Test
	void aUserOfAnotherServerBringsTheChannelBack() throws IOException, InterruptedException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_CHANNEL_DELAY, "60", clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #lost :@carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findChannel("#lost") == null);
		TestClient again = link(s, HUB_NAME, HUB_PASSWORD);
		again.send("NICK erin 1 erinu erin.example.org 1 + :Erin");
		again.send(":"+HUB_NAME+" NJOIN #lost :@erin");
		sync(again);
		TestClient alice = register(s, "alice");
		alice.send("JOIN #lost");
		alice.readCommand("366");
		assertFalse(s.getNode().findChannel("#lost").isOperator(s.getNode().findUser("alice")));
	}

	@Test
	void aNicknameChangedWhileAMessageWasOnTheWay() throws IOException {
		IrcServer s = start(null, null, new TestClock());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #chat :@carl");
		TestClient bob = register(s, "bob");
		bob.send("JOIN #chat");
		bob.readCommand("366");
		bob.send("NICK bobby");
		bob.readCommand("NICK");
		// the other server kicks "bob" before it has heard of the new name (RFC 2813 section 5.6)
		hub.send(":carl KICK #chat bob :out");
		IrcMessage kick = bob.readCommand("KICK");
		assertEquals("bob", kick.getParam(1));
		assertFalse(s.getNode().findChannel("#chat").isMember(s.getNode().findUser("bobby")));
	}

	@Test
	void modeRIsForTheCreatorOfASafeChannel() throws IOException {
		IrcServer s = start(IrcNode.PROPERTY_REOP_DELAY, "60", new TestClock());
		TestClient alice = register(s, "alice");
		alice.send("JOIN !!room,#plain");
		alice.readCommand("366");
		alice.readCommand("366");
		IrcChannel safe = s.getNode().getChannels().stream().filter(IrcChannel::isSafe).findFirst().get();
		TestClient bob = register(s, "bob");
		bob.send("JOIN "+safe.getName());
		bob.readCommand("366");
		alice.send("MODE #plain +r");
		alice.readCommand("472");
		alice.send("MODE "+safe.getName()+" +o bob");
		alice.readCommand("MODE");
		bob.send("MODE "+safe.getName()+" +r");
		bob.readCommand("482");
		alice.send("MODE "+safe.getName()+" +r");
		assertEquals("+r", alice.readCommand("MODE").getParam(1));
		assertTrue(safe.hasFlag('r'));
		alice.send("MODE "+safe.getName()+" -r");
		assertEquals("-r", alice.readCommand("MODE").getParam(1));
	}

	@Test
	void aChannelWithModeRGetsAnOperatorBack() throws IOException {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_REOP_DELAY, "60", clock);
		TestClient alice = register(s, "alice");
		alice.send("JOIN !!room");
		alice.readCommand("366");
		IrcChannel safe = s.getNode().getChannels().stream().filter(IrcChannel::isSafe).findFirst().get();
		alice.send("MODE "+safe.getName()+" +r");
		alice.readCommand("MODE");
		TestClient bob = register(s, "bob");
		bob.send("JOIN "+safe.getName());
		bob.readCommand("366");
		alice.send("PART "+safe.getName());
		alice.readCommand("PART");
		IrcUser bobUser = s.getNode().findUser("bob");
		assertFalse(safe.isOperator(bobUser));
		// the wait begins when the node sees the channel without an operator
		s.getNode().reopCheck();
		clock.advance(30);
		s.getNode().reopCheck();
		assertFalse(safe.isOperator(bobUser));
		clock.advance(60);
		s.getNode().reopCheck();
		IrcMessage mode = bob.readCommand("MODE");
		assertEquals(safe.getName(), mode.getParam(0));
		assertEquals("+o", mode.getParam(1));
		assertEquals("bob", mode.getParam(2));
		assertTrue(safe.isOperator(bobUser));
		assertNotNull(mode.getPrefix());
	}

	/** A safe channel with only a user of the other server in it, which is lost to a split */
	private IrcServer splitSafeChannel(String delaySetting, String delay, TestClock clock) throws Exception {
		IrcServer s = start(delaySetting, delay, clock);
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN !ABCDEtalk :@carl");
		sync(hub);
		assertNotNull(s.getNode().findChannel("!ABCDEtalk"));
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		return s;
	}

	@Test
	void aSafeChannelThatLostMembersToASplitCannotBeMadeAgainForTheDelayAndTheLookAhead() throws Exception {
		TestClock clock = new TestClock();
		IrcServer s = splitSafeChannel(IrcNode.PROPERTY_CHANNEL_DELAY, "60", clock);
		assertNull(s.getNode().findChannel("!ABCDEtalk"));
		TestClient alice = register(s, "alice");
		// RFC 2811 section 5.2.2, and 5.2.3's look-ahead keeps it longer than the delay
		alice.send("JOIN !!talk");
		alice.readCommand("437");
		clock.advance(61);
		alice.send("JOIN !!talk");
		alice.readCommand("437");
		// another short name is not touched
		alice.send("JOIN !!other");
		alice.readCommand("JOIN");
		clock.advance(3*24*3600);
		alice.send("JOIN !!talk");
		alice.readCommand("JOIN");
	}

	@Test
	void theLookAheadIsASetting() throws Exception {
		TestClock clock = new TestClock();
		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_CHANNEL_DELAY, "60");
		p.setProperty(IrcNode.PROPERTY_SAFE_LOOK_AHEAD, "10");
		IrcNode node = new IrcNode(p);
		node.setClock(clock);
		// the name is held for the longer of this and the channel delay (60 seconds here)
		assertEquals(10, node.getSafeLookAhead());
		IrcServer s = start(node, new Properties());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN !ABCDEtalk :carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		TestClient alice = register(s, "alice");
		clock.advance(30);
		alice.send("JOIN !!talk");
		alice.readCommand("437");
		clock.advance(31);
		alice.send("JOIN !!talk");
		alice.readCommand("JOIN");
	}

	@Test
	void withoutAChannelDelayASafeChannelIsNotTracked() throws Exception {
		TestClock clock = new TestClock();
		IrcServer s = splitSafeChannel(null, null, clock);
		TestClient alice = register(s, "alice");
		alice.send("JOIN !!talk");
		alice.readCommand("JOIN");
	}

	@Test
	void aSafeChannelThatIsStillThereCanBeJoinedWhateverTheDelay() throws Exception {
		TestClock clock = new TestClock();
		IrcServer s = start(IrcNode.PROPERTY_CHANNEL_DELAY, "60", clock);
		TestClient alice = register(s, "alice");
		alice.send("JOIN !!talk");
		IrcMessage join = alice.readCommand("JOIN");
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN "+join.getParam(0)+" :carl");
		sync(hub);
		hub.close();
		await(() -> s.getNode().findUser("carl") == null);
		TestClient bob = register(s, "bob");
		bob.send("JOIN "+join.getParam(0));
		bob.readCommand("JOIN");
		// but its short name can't be made again beside it
		bob.send("JOIN !!talk");
		bob.readCommand("437");
	}
}
