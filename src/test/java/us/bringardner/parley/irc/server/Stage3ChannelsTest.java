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
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (b2): the channels and members of other servers (RFC 2813 sections 4.2 and 4.3, 5.3.2).
 */
class Stage3ChannelsTest extends ServerTestBase {

	private TestClient link(IrcServer s, String name, String password) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+password+" 0210 IRC|test");
		c.send("SERVER "+name+" 1 1 :A test server");
		c.readCommand("SERVER");
		return c;
	}

	private static List<IrcMessage> sync(TestClient c) throws IOException {
		c.send("PING sync");
		return c.readUntil(m -> m.is("PONG"));
	}

	private static boolean has(List<IrcMessage> got, String command) {
		return got.stream().anyMatch(m -> m.is(command));
	}

	@Test
	void theBurstHasTheChannelsButNotTheLocalOnes() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		alice.send("JOIN #chat,&here");
		alice.readCommand("366");
		alice.readCommand("366");
		alice.send("MODE #chat +nt");
		alice.send("MODE #chat +b bad!*@*");
		TestClient bob = register(s, "bob");
		bob.send("JOIN #chat");
		bob.readCommand("366");
		alice.send("MODE #chat +v bob");
		sync(alice);
		TestClient hub = connect(s);
		hub.send("PASS "+HUB_PASSWORD+" 0210 IRC|test");
		hub.send("SERVER "+HUB_NAME+" 1 1 :A test server");
		IrcMessage njoin = hub.readCommand("NJOIN");
		assertEquals("#chat", njoin.getParam(0));
		assertEquals("@alice,+bob", njoin.getParam(1));
		IrcMessage mode = hub.readCommand("MODE");
		assertEquals("#chat", mode.getParam(0));
		assertTrue(mode.getParam(1).contains("n") && mode.getParam(1).contains("t"));
		IrcMessage ban = hub.readCommand("MODE");
		assertEquals(List.of("#chat", "+b", "bad!*@*"), ban.getParams());
		// no &here
		assertFalse(has(sync(hub), "NJOIN"));
	}

	@Test
	void aLocalJoinPartTopicModeKickAndMessageGoToTheLink() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		TestClient alice = register(s, "alice");
		hub.readCommand("NICK");
		alice.send("JOIN #chat");
		alice.readCommand("366");
		// the one that makes the channel is its operator on every server (RFC 2813 section 4.2.1)
		IrcMessage join = hub.readCommand("JOIN");
		assertEquals("alice", join.getPrefix().getName());
		assertEquals("#chat\u0007o", join.getParam(0));
		TestClient bob = register(s, "bob");
		hub.readCommand("NICK");
		bob.send("JOIN #chat");
		bob.readCommand("366");
		assertEquals("#chat", hub.readCommand("JOIN").getParam(0));
		alice.send("TOPIC #chat :hello there");
		assertEquals(List.of("#chat", "hello there"), hub.readCommand("TOPIC").getParams());
		alice.send("MODE #chat +m");
		assertEquals(List.of("#chat", "+m"), hub.readCommand("MODE").getParams());
		bob.send("PRIVMSG #chat :talk");
		// no remote member yet: not sent to the server
		assertFalse(has(sync(hub), "PRIVMSG"));
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #chat :carl");
		sync(hub);
		alice.send("PRIVMSG #chat :now you hear");
		IrcMessage msg = hub.readCommand("PRIVMSG");
		assertEquals("alice", msg.getPrefix().getName());
		assertEquals(List.of("#chat", "now you hear"), msg.getParams());
		alice.send("KICK #chat bob :out");
		IrcMessage kick = hub.readCommand("KICK");
		assertEquals(List.of("#chat", "bob", "out"), kick.getParams());
		bob.send("JOIN #chat");
		assertEquals("bob", hub.readCommand("JOIN").getPrefix().getName());
		alice.send("PART #chat :bye");
		IrcMessage part = hub.readCommand("PART");
		assertEquals("alice", part.getPrefix().getName());
		// a channel of this server alone stays here
		alice.send("JOIN &local");
		alice.send("PRIVMSG &local :x");
		assertFalse(has(sync(hub), "JOIN"));
	}

	@Test
	void membersOfTheOtherServerAreOnTheChannel() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send("NICK dana 1 danau dana.example.org 1 + :Dana");
		hub.send(":"+HUB_NAME+" NJOIN #chat :@carl,+dana");
		hub.send(":"+HUB_NAME+" MODE #chat +nt");
		hub.send(":carl TOPIC #chat :set far away");
		sync(hub);
		IrcChannel ch = s.getNode().findChannel("#chat");
		assertNotNull(ch);
		assertEquals(2, ch.getMemberCount());
		assertTrue(ch.hasFlag('n'));
		assertEquals("set far away", ch.getTopic());
		TestClient alice = register(s, "alice");
		alice.send("JOIN #chat");
		// she is not the first: no operator; the topic and the members are as the other server has them
		assertEquals("set far away", alice.readCommand("332").getLastParam());
		String names = alice.readCommand("353").getLastParam();
		assertTrue(names.contains("@carl") && names.contains("+dana") && names.contains(" alice"), names);
		assertFalse(ch.isOperator(s.getNode().findUser("alice")));
		// the other server's joins, parts and messages reach her
		hub.send("NICK erin 1 erinu erin.example.org 1 + :Erin");
		hub.send(":erin JOIN #chat");
		IrcMessage join = alice.readCommand("JOIN");
		assertEquals("erin", join.getPrefix().getName());
		hub.send(":carl PRIVMSG #chat :hello alice");
		IrcMessage msg = alice.readCommand("PRIVMSG");
		assertEquals("carl", msg.getPrefix().getName());
		assertEquals("hello alice", msg.getLastParam());
		hub.send(":carl MODE #chat +v erin");
		assertEquals(List.of("#chat", "+v", "erin"), alice.readCommand("MODE").getParams());
		assertTrue(ch.isVoiced(s.getNode().findUser("erin")));
		hub.send(":carl KICK #chat erin :bye");
		alice.readCommand("KICK");
		assertFalse(ch.isMember(s.getNode().findUser("erin")));
		hub.send(":dana PART #chat :later");
		assertEquals("dana", alice.readCommand("PART").getPrefix().getName());
		// a kick of her
		hub.send(":carl KICK #chat alice :no");
		alice.readCommand("KICK");
		assertFalse(ch.isMember(s.getNode().findUser("alice")));
	}

	@Test
	void aMessageGoesOnlyToTheServersWithMembers() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		TestClient spoke = link(s, SPOKE_NAME, SPOKE_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #chat :carl");
		sync(hub);
		TestClient alice = register(s, "alice");
		alice.send("JOIN #chat");
		alice.readCommand("366");
		alice.send("PRIVMSG #chat :hi");
		assertEquals("hi", hub.readCommand("PRIVMSG").getLastParam());
		assertFalse(has(sync(spoke), "PRIVMSG"));
		// what the hub says is not sent back to it
		hub.send(":carl PRIVMSG #chat :yo");
		alice.readCommand("PRIVMSG");
		assertFalse(has(sync(hub), "PRIVMSG"));
	}

	@Test
	void aQuitOrASplitTakesTheUserOffItsChannels() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send("NICK lee 2 leeu lee.example.org 7 + :Lee");
		hub.send(":"+HUB_NAME+" NJOIN #chat :carl,lee");
		hub.send(":"+HUB_NAME+" NJOIN #only :lee");
		sync(hub);
		TestClient alice = register(s, "alice");
		alice.send("JOIN #chat");
		alice.readCommand("366");
		hub.send(":carl QUIT :away");
		IrcMessage quit = alice.readCommand("QUIT");
		assertEquals("carl", quit.getPrefix().getName());
		assertEquals(2, s.getNode().findChannel("#chat").getMemberCount());
		hub.send(":"+HUB_NAME+" SQUIT leaf.example.net :split");
		assertEquals("lee", alice.readCommand("QUIT").getPrefix().getName());
		// the channel with only that user is gone
		sync(hub);
		assertNull(s.getNode().findChannel("#only"));
		assertEquals(1, s.getNode().findChannel("#chat").getMemberCount());
	}

	@Test
	void aRemoteNickChangeIsToldToItsChannels() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		hub.send(":"+HUB_NAME+" NJOIN #chat :carl");
		TestClient alice = register(s, "alice");
		alice.send("JOIN #chat");
		alice.readCommand("366");
		hub.send(":carl NICK karl");
		IrcMessage nick = alice.readCommand("NICK");
		assertEquals("carl", nick.getPrefix().getName());
		assertEquals("karl", nick.getParam(0));
		assertTrue(s.getNode().findChannel("#chat").isMember(s.getNode().findUser("karl")));
	}

	@Test
	void inviteAcrossServers() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = link(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK carl 1 carlu carl.example.org 1 + :Carl");
		TestClient alice = register(s, "alice");
		hub.readCommand("NICK");
		alice.send("JOIN #chat");
		alice.readCommand("366");
		alice.send("INVITE carl #chat");
		IrcMessage inv = hub.readCommand("INVITE");
		assertEquals("alice", inv.getPrefix().getName());
		assertEquals(List.of("carl", "#chat"), inv.getParams());
		hub.send(":carl INVITE alice #other");
		assertEquals("#other", alice.readCommand("INVITE").getParam(1));
	}
}
