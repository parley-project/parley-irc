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
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 2 step (d): the anonymous flag a (RFC 2811 section 4.2.1) and the quiet flag q (section 4.2.5).
 */
class Stage2AnonymousQuietTest extends ServerTestBase {

	private static final String MASK = "anonymous!anonymous@anonymous.";

	/** Everything the server sends until it has answered a PING */
	private static List<IrcMessage> sync(TestClient c) throws IOException {
		c.send("PING sync");
		return c.readUntil(m -> m.is("PONG"));
	}

	private static List<IrcMessage> join(TestClient c, String channel) throws IOException {
		c.send("JOIN "+channel);
		return c.readUntil(m -> m.is("366") || m.is("403") || m.is("437") || m.is("474"));
	}

	private static boolean has(List<IrcMessage> got, String command) {
		return got.stream().anyMatch(m -> m.is(command));
	}

	/** alice makes &room anonymous and bob joins it */
	private TestClient[] anonymousRoom(IrcServer s) throws IOException {
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		join(alice, "&room");
		alice.send("MODE &room +a");
		assertEquals("+a", alice.readCommand("MODE").getParam(1));
		join(bob, "&room");
		return new TestClient[] { alice, bob };
	}

	@Test
	void anAnonymousChannelMasksTheOriginOfWhatMembersSend() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient[] c = anonymousRoom(s);
		TestClient alice = c[0], bob = c[1];
		// bob's JOIN reached alice from "anonymous"
		assertEquals(MASK, alice.readCommand("JOIN").getPrefix().toString());
		bob.send("PRIVMSG &room :hello");
		IrcMessage got = alice.readCommand("PRIVMSG");
		assertEquals(MASK, got.getPrefix().toString());
		assertEquals("hello", got.getParam(1));
		bob.send("NOTICE &room :note");
		assertEquals(MASK, alice.readCommand("NOTICE").getPrefix().toString());
		bob.send("TOPIC &room :new");
		assertEquals(MASK, alice.readCommand("TOPIC").getPrefix().toString());
		// the member who sent it sees itself as itself
		assertTrue(bob.readCommand("TOPIC").getPrefix().toString().startsWith("bob!"));
		alice.send("MODE &room +m");
		assertEquals(MASK, bob.readCommand("MODE").getPrefix().toString());
		bob.send("PART &room :bye");
		assertEquals(MASK, alice.readCommand("PART").getPrefix().toString());
	}

	@Test
	void namesWhoAndWhoisDoNotShowOthers() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient[] c = anonymousRoom(s);
		TestClient alice = c[0], bob = c[1];
		bob.send("NAMES &room");
		IrcMessage names = bob.readCommand("353");
		assertEquals("bob", names.getParam(names.getParamCount()-1));
		bob.send("WHO &room");
		List<IrcMessage> who = bob.readUntil(m -> m.is("315"));
		assertEquals(1, who.stream().filter(m -> m.is("352")).count());
		assertEquals("bob", who.stream().filter(m -> m.is("352")).findFirst().get().getParam(5));
		bob.send("WHOIS alice");
		List<IrcMessage> whois = bob.readUntil(m -> m.is("318"));
		assertTrue(has(whois, "311"));
		assertFalse(has(whois, "319"));
		// one's own channels are still shown to oneself
		alice.send("WHOIS alice");
		assertTrue(has(alice.readUntil(m -> m.is("318")), "319"));
		// NAMES with no channel names lists no one from the channel either
		bob.send("NAMES");
		assertFalse(bob.readUntil(m -> m.is("366")).stream().anyMatch(m -> m.is("353") && m.getParam(m.getParamCount()-1).contains("alice")));
	}

	@Test
	void theModeIsOnlyForAmpersandAndSafeChannels() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		join(alice, "#net");
		alice.send("MODE #net +a");
		alice.readCommand("472");
		join(alice, "+plus");
		alice.send("MODE +plus +a");
		alice.readCommand("477");
		// no user sets q (RFC 2811 4.2.5)
		join(alice, "&room");
		alice.send("MODE &room +q");
		alice.readCommand("472");
		// on & the operators toggle it, others can't
		TestClient bob = register(s, "bob");
		join(bob, "&room");
		bob.send("MODE &room +a");
		bob.readCommand("482");
		alice.send("MODE &room +a");
		alice.readCommand("MODE");
		alice.send("MODE &room -a");
		assertEquals("-a", alice.readCommand("MODE").getParam(1));
	}

	/** RFC 2811 4.2.1: on a safe channel only the creator sets it, and it can't be unset */
	@Test
	void onASafeChannelOnlyTheCreatorSetsItAndItStays() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		String full = join(alice, "!!Room").get(0).getParam(0);
		join(bob, full);
		alice.readCommand("JOIN");
		alice.send("MODE "+full+" +o bob");
		alice.readCommand("MODE");
		bob.send("MODE "+full+" +a");
		assertEquals("Only the channel creator can set the anonymous mode", bob.readCommand("482").getLastParam());
		alice.send("MODE "+full+" +a");
		assertEquals("+a", alice.readCommand("MODE").getParam(1));
		alice.send("MODE "+full+" -a");
		assertEquals("The anonymous mode of a safe channel can't be cleared", alice.readCommand("482").getLastParam());
		alice.send("MODE "+full);
		assertTrue(alice.readCommand("324").getParam(2).contains("a"));
	}

	@Test
	void noUserHasTheNicknameAnonymous() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		c.send("NICK Anonymous");
		c.readCommand("432");
		c.send("NICK alice");
		c.send("USER alice 0 * :alice");
		c.readCommand("001");
		c.send("NICK ANONYMOUS");
		c.readCommand("432");
		c.send("NICK bob");
		assertEquals("bob", c.readCommand("NICK").getParam(0));
	}

	@Test
	void leavingAnAnonymousChannelIsAMaskedPartNotAQuit() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient[] c = anonymousRoom(s);
		TestClient alice = c[0], bob = c[1];
		TestClient carol = register(s, "carol");
		join(carol, "#open");
		join(bob, "#open");
		carol.readCommand("JOIN");
		alice.readUntil(m -> m.is("JOIN"));
		// a nickname change reaches the members of the open channel, not the anonymous one
		bob.send("NICK robert");
		assertEquals("robert", carol.readCommand("NICK").getParam(0));
		List<IrcMessage> aliceSaw = sync(alice);
		assertFalse(has(aliceSaw, "NICK"));
		bob.send("QUIT :gone");
		IrcMessage part = alice.readCommand("PART");
		assertEquals(MASK, part.getPrefix().toString());
		assertFalse(has(sync(alice), "QUIT"));
		assertTrue(carol.readCommand("QUIT").getParam(0).contains("gone"));
	}

	@Test
	void aQuietChannelSeemsToHoldOnlyTheUser() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		join(alice, "&notices");
		// only a server sets q
		s.getNode().findChannel("&notices").setFlag('q', true);
		TestClient bob = register(s, "bob");
		List<IrcMessage> got = join(bob, "&notices");
		assertTrue(has(got, "JOIN"));
		IrcMessage names = got.stream().filter(m -> m.is("353")).findFirst().get();
		assertEquals("bob", names.getParam(names.getParamCount()-1));
		// alice was told nothing of bob's join, nor of his nickname change or his leaving
		assertFalse(has(sync(alice), "JOIN"));
		bob.send("NICK robert");
		bob.readCommand("NICK");
		assertFalse(has(sync(alice), "NICK"));
		bob.send("PART &notices");
		bob.readCommand("PART");
		assertFalse(has(sync(alice), "PART"));
		join(bob, "&notices");
		bob.send("QUIT :bye");
		assertFalse(has(sync(alice), "QUIT"));
		// what members say is still sent
		TestClient carol = register(s, "carol");
		join(carol, "&notices");
		carol.send("PRIVMSG &notices :hi");
		assertEquals("hi", alice.readCommand("PRIVMSG").getParam(1));
		carol.send("WHO &notices");
		assertEquals(1, carol.readUntil(m -> m.is("315")).stream().filter(m -> m.is("352")).count());
	}
}
