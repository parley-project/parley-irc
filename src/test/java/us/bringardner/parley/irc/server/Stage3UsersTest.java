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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (b1): the users of other servers (RFC 2813 sections 4.1.3, 5.3.2 and 6.2.1; decisions D75 and D80).
 */
class Stage3UsersTest extends ServerTestBase {

	private TestClient hub(IrcServer s) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+HUB_PASSWORD+" 0210 IRC|test");
		c.send("SERVER "+HUB_NAME+" 1 1 :A test server");
		c.readCommand("SERVER");
		return c;
	}

	private static void sync(TestClient c) throws IOException {
		c.send("PING sync");
		c.readCommand("PONG");
	}

	@Test
	void aUserOfTheOtherServerIsKnownAndIsOnItsServer() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send("NICK bob 1 bobu bob.example.org 1 +i :Bob Real");
		sync(hub);
		IrcUser bob = s.getNode().findUser("BOB");
		assertTrue(bob instanceof RemoteUser);
		assertEquals(HUB_NAME, bob.getServerName("x"));
		assertTrue(bob.hasMode('i'));
		assertEquals(1, bob.getHopCount());
		TestClient alice = register(s, "alice");
		alice.send("WHOIS bob");
		IrcMessage server = alice.readCommand("312");
		assertEquals(HUB_NAME, server.getParam(2));
		// not counted as a user of this server
		alice.send("LUSERS");
		assertTrue(alice.readCommand("255").getLastParam().startsWith("I have 1 clients and 1 servers"));
		// its nickname is taken
		TestClient other = connect(s);
		other.send("NICK bob");
		other.readCommand("433");
	}

	@Test
	void theBurstAndLaterUsersGoToTheLink() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient hub = connect(s);
		hub.send("PASS "+HUB_PASSWORD+" 0210 IRC|test");
		hub.send("SERVER "+HUB_NAME+" 1 1 :A test server");
		IrcMessage nick = hub.readCommand("NICK");
		assertEquals("alice", nick.getParam(0));
		assertEquals("1", nick.getParam(1));
		assertEquals("1", nick.getParam(4));
		TestClient later = register(s, "carol");
		assertEquals("carol", hub.readCommand("NICK").getParam(0));
		// a nickname change and a quit are passed on with the nickname as prefix
		later.send("NICK carla");
		IrcMessage change = hub.readCommand("NICK");
		assertEquals("carol", change.getPrefix().getName());
		assertEquals("carla", change.getParam(0));
		later.send("QUIT :bye");
		IrcMessage quit = hub.readCommand("QUIT");
		assertEquals("carla", quit.getPrefix().getName());
		assertNotNull(alice);
	}

	@Test
	void nickChangeAndQuitOfARemoteUser() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send("NICK bob 1 bobu bob.example.org 1 + :Bob");
		hub.send(":bob NICK robert");
		sync(hub);
		assertNull(s.getNode().findUser("bob"));
		assertTrue(s.getNode().findUser("robert") instanceof RemoteUser);
		hub.send(":robert QUIT :gone");
		sync(hub);
		assertNull(s.getNode().findUser("robert"));
	}

	@Test
	void messagesGoBothWays() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send("NICK bob 1 bobu bob.example.org 1 + :Bob");
		TestClient alice = register(s, "alice");
		hub.readCommand("NICK");
		alice.send("PRIVMSG bob :hello");
		IrcMessage got = hub.readCommand("PRIVMSG");
		assertEquals("alice", got.getPrefix().getName());
		assertEquals(List.of("bob", "hello"), got.getParams());
		hub.send(":bob PRIVMSG alice :hi back");
		IrcMessage in = alice.readCommand("PRIVMSG");
		assertEquals("bob", in.getPrefix().getName());
		assertEquals("hi back", in.getLastParam());
		hub.send(":bob NOTICE alice :note");
		assertEquals("note", alice.readCommand("NOTICE").getLastParam());
		hub.send(":bob PRIVMSG nobody :x");
		hub.readCommand("401");
	}

	@Test
	void sameNicknameKillsBoth() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient hub = hub(s);
		hub.readCommand("NICK");
		hub.send("NICK alice 1 other other.example.org 1 + :Other Alice");
		// the user of this server is killed, and the other server told, so it kills its own
		IrcMessage kill = hub.readCommand("KILL");
		assertEquals("alice", kill.getParam(0));
		assertTrue(kill.getLastParam().contains("collision"));
		alice.readCommand("KILL");
		assertTrue(alice.closedByServer());
		sync(hub);
		assertNull(s.getNode().findUser("alice"));
	}

	@Test
	void killOfARemoteUserAndFromTheOtherServer() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send("NICK bob 1 bobu bob.example.org 1 + :Bob");
		TestClient alice = register(s, "alice");
		hub.readCommand("NICK");
		hub.send(":"+HUB_NAME+" KILL alice :test");
		alice.readCommand("KILL");
		assertTrue(alice.closedByServer());
		hub.send(":"+HUB_NAME+" KILL bob :test");
		sync(hub);
		assertNull(s.getNode().findUser("bob"));
	}

	@Test
	void aMessageFromAUserOfAnotherLinkIsAKill() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		TestClient alice = register(s, "alice");
		hub.readCommand("NICK");
		// the hub can't speak for alice: she is on this server (RFC 2813 section 3.3)
		hub.send(":alice PRIVMSG alice :spoof");
		hub.readCommand("KILL");
		alice.readCommand("KILL");
		// an unknown prefix is discarded
		hub.send(":ghost PRIVMSG x :y");
		sync(hub);
	}

	@Test
	void aSplitRemovesItsUsers() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		hub.send("NICK bob 1 bobu bob.example.org 1 + :Bob");
		hub.send("NICK lee 2 leeu lee.example.org 7 + :Lee");
		sync(hub);
		assertEquals(HUB_NAME, s.getNode().findUser("bob").getServerName("x"));
		assertEquals("leaf.example.net", s.getNode().findUser("lee").getServerName("x"));
		hub.send(":"+HUB_NAME+" SQUIT leaf.example.net :split");
		sync(hub);
		assertNull(s.getNode().findUser("lee"));
		assertNotNull(s.getNode().findUser("bob"));
		hub.close();
		// the server notices the connection is gone when it gets to it
		for (int i = 0; i < 200 && s.getNode().findUser("bob") != null; i++) {
			Thread.sleep(25);
		}
		TestClient alice = register(s, "alice");
		alice.send("WHOIS bob");
		alice.readCommand("401");
	}

	@Test
	void badNickMessageClosesTheLink() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send("NICK bob 1 bobu bob.example.org 99 + :Bob");
		hub.readCommand("ERROR");
		assertTrue(hub.closedByServer());
	}
}
