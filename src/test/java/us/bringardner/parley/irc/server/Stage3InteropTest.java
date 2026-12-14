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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (e): a scripted peer that speaks the RFC 2813 sequence the way another implementation (ngIRCd is the model)
 * does, instead of the way this server does: a version with the {@code -IRC+} suffix and a flag list, a
 * server introduced with a token, a burst of servers, users and then channels with NJOIN, and an ERROR on the way out.
 * Decision D91. It proves the RFC text; it is not a test against ngIRCd itself.
 */
class Stage3InteropTest extends ServerTestBase {

	private static void sync(TestClient c) throws IOException {
		c.send("PING sync");
		c.readCommand("PONG");
	}

	private static void await(BooleanSupplier condition) throws InterruptedException {
		long end = System.currentTimeMillis()+5000;
		while( !condition.getAsBoolean() && System.currentTimeMillis() < end ) {
			Thread.sleep(20);
		}
		assertTrue(condition.getAsBoolean());
	}

	private TestClient peer(IrcServer s) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+HUB_PASSWORD+" 0210-IRC+ ngIRCd|26:CHLMSXZ");
		c.send("SERVER "+HUB_NAME+" 1 1 :Peer in the style of ngIRCd");
		c.readCommand("SERVER");
		return c;
	}

	@Test
	void aPeerWithAnImplementationVersionAndFlagsIsAccepted() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient peer = connect(s);
		peer.send("PASS "+HUB_PASSWORD+" 0210-IRC+ ngIRCd|26:CHLMSXZ");
		peer.send("SERVER "+HUB_NAME+" 1 1 :Peer in the style of ngIRCd");
		IrcMessage pass = peer.readCommand("PASS");
		assertNotNull(pass);
		peer.readCommand("SERVER");
		assertNotNull(s.getNode().findServer(HUB_NAME));
	}

	@Test
	void aBehindServerBurstAndItsUsersAndChannelsAreKnown() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient peer = peer(s);
		// the order of RFC 2813 4.1.2: servers, then users, then channels
		peer.send(":"+HUB_NAME+" SERVER behind.example.org 2 2 :Server behind the peer");
		peer.send(":behind.example.org NICK carol 2 carolu c.example.org 2 +i :Carol");
		peer.send("NICK dave 1 daveu d.example.org 1 +o :Dave");
		peer.send(":"+HUB_NAME+" NJOIN #lounge :@dave,+carol");
		sync(peer);
		RemoteUser carol = (RemoteUser) s.getNode().findUser("carol");
		assertEquals("behind.example.org", carol.getServerName("x"));
		assertEquals(2, carol.getHopCount());
		IrcChannel lounge = s.getNode().findChannel("#lounge");
		assertNotNull(lounge);
		assertTrue(lounge.isMember(s.getNode().findUser("dave")));
		TestClient alice = register(s, "alice");
		alice.send("JOIN #lounge");
		IrcMessage names = alice.readCommand("353");
		assertTrue(names.getLastParam().contains("@dave"));
		assertTrue(names.getLastParam().contains("+carol"));
	}

	@Test
	void messagesFromAndToThePeerCarryTheNicknameAsPrefix() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient peer = peer(s);
		peer.send("NICK dave 1 daveu d.example.org 1 + :Dave");
		sync(peer);
		TestClient alice = register(s, "alice");
		peer.send(":dave PRIVMSG alice :hello from afar");
		IrcMessage m = alice.readCommand("PRIVMSG");
		assertEquals("dave", m.getPrefix().toString().replaceAll("!.*", ""));
		alice.send("PRIVMSG dave :and back");
		IrcMessage back = peer.readCommand("PRIVMSG");
		assertEquals("alice", back.getPrefix().toString());
		assertEquals("and back", back.getLastParam());
	}

	@Test
	void aPingFromThePeerIsAnsweredAndTheLinkEndsOnItsError() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient peer = peer(s);
		peer.send("NICK dave 1 daveu d.example.org 1 + :Dave");
		sync(peer);
		peer.send("PING "+HUB_NAME+" "+s.getNode().getName());
		peer.readCommand("PONG");
		peer.send("ERROR :Closing Link");
		TestClient alice = register(s, "alice");
		await(() -> s.getNode().findUser("dave") == null && s.getNode().findServer(HUB_NAME) == null);
		alice.send("WHOIS dave");
		alice.readCommand("401");
	}

	@Test
	void aPeerThatAsksForCompressionIsAnsweredWithoutItWhenThisServerDoesNotWantIt() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient peer = connect(s);
		peer.send("PASS "+HUB_PASSWORD+" 0210-IRC+ ngIRCd|26:CHLMSXZ Z");
		peer.send("SERVER "+HUB_NAME+" 1 1 :Peer that compresses");
		IrcMessage pass = peer.readCommand("PASS");
		assertEquals(3, pass.getParamCount());
		peer.readCommand("SERVER");
		// the link works as it is, uncompressed
		sync(peer);
		assertNotNull(s.getNode().findServer(HUB_NAME));
	}

	@Test
	void aPeerThatRequiresTheProtectionsIsRefusedWhenThisServerDoesNotHaveThem() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient peer = connect(s);
		peer.send("PASS "+HUB_PASSWORD+" 0210 IRC| P");
		peer.send("SERVER "+HUB_NAME+" 1 1 :Peer with protections");
		IrcMessage error = peer.readCommand("ERROR");
		assertTrue(error.getLastParam().contains("protections"));
		assertTrue(s.getNode().findServer(HUB_NAME) == null);
	}

	@Test
	void aPeerThatRequiresTheProtectionsLinksWhenThisServerHasThemAndIsToldSo() throws IOException {
		java.util.Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_NICK_DELAY, "60");
		p.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "2s");
		IrcServer s = start(new IrcNode(p), new java.util.Properties());
		TestClient peer = connect(s);
		peer.send("PASS "+HUB_PASSWORD+" 0210 IRC| P");
		peer.send("SERVER "+HUB_NAME+" 1 1 :Peer with protections");
		IrcMessage pass = peer.readCommand("PASS");
		assertEquals("P", pass.getParam(3));
		peer.readCommand("SERVER");
		assertNotNull(s.getNode().findServer(HUB_NAME));
	}
}
