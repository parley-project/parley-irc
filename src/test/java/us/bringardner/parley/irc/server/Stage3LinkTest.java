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
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 step (a): a connection that sends PASS and then SERVER is a link to another server (RFC 2813
 * sections 4.1 and 5.3), logged in against the user registry with the link permission (D72 to D74).
 */
class Stage3LinkTest extends ServerTestBase {

	/** A connection that is a server of the network: PASS then SERVER; returns what this server answered first */
	private List<IrcMessage> link(TestClient c, String name, String password) throws IOException {
		c.send("PASS "+password+" 0210 IRC|test");
		c.send("SERVER "+name+" 1 1 :A test server");
		return c.readUntil(m -> m.is("SERVER"));
	}

	private static List<IrcMessage> sync(TestClient c) throws IOException {
		c.send("PING sync");
		return c.readUntil(m -> m.is("PONG"));
	}

	@Test
	void aServerWithTheLinkPermissionLinks() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		List<IrcMessage> got = link(hub, HUB_NAME, HUB_PASSWORD);
		// this server answers with its own PASS and SERVER (RFC 2813 section 4.1)
		IrcMessage pass = got.stream().filter(m -> m.is("PASS")).findFirst().get();
		assertEquals("0210", pass.getParam(1));
		assertEquals("parley-irc|", pass.getParam(2));
		IrcMessage server = got.get(got.size()-1);
		assertEquals(List.of("irc.example.net", "1"), server.getParams().subList(0, 2));
		assertEquals(3, server.getParamCount(), "RFC 1459 form: name, hop count, info (D116)");
		RemoteServer peer = s.getNode().findServer("HUB.example.net");
		assertNotNull(peer);
		assertEquals(HUB_NAME, peer.getName());
		assertEquals(1, peer.getHopCount());
		assertTrue(peer.isPeer());
		assertEquals(1, s.getNode().getServers().size());
		// a link is not a user: it is not counted as one, and answers PING
		assertEquals(0, s.getNode().getUserCount());
		hub.send("PING :hello");
		IrcMessage pong = hub.readCommand("PONG");
		assertEquals(List.of("irc.example.net", "hello"), pong.getParams());
		// LUSERS counts it
		TestClient alice = register(s, "alice");
		alice.send("LUSERS");
		assertTrue(alice.readCommand("251").getLastParam().endsWith("on 2 servers"));
	}

	@Test
	void aLinkIsNotHeldBackByFloodControl() throws IOException {
		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_FLOOD_PENALTY, "2s");
		p.setProperty(IrcNode.PROPERTY_FLOOD_LIMIT, "1s");
		IrcServer s = start(p);
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		long start = System.currentTimeMillis();
		StringBuilder burst = new StringBuilder();
		for (int i = 0; i < 8; i++) {
			burst.append("PING ").append(i).append("\r\n");
		}
		hub.sendRaw(burst.toString());
		for (int i = 0; i < 8; i++) {
			assertEquals(Integer.toString(i), hub.readCommand("PONG").getParam(1));
		}
		assertTrue(System.currentTimeMillis()-start < 1500, "a user would wait 2s for each of these");
	}

	@Test
	void serverIsAcceptedWithOrWithoutHopCountAndToken() throws IOException {
		IrcServer s = start(nodeSettings());
		// ngIRCd's form (name and info), then RFC 1459's (name, hop count, info): D116
		TestClient ng = connect(s);
		ng.send("PASS "+HUB_PASSWORD+" 0210-IRC+ ngIRCd|26:CHLMSXZ");
		ng.send("SERVER "+HUB_NAME+" :name and info");
		assertEquals(3, ng.readCommand("SERVER").getParamCount());
		RemoteServer peer = s.getNode().findServer(HUB_NAME);
		assertNotNull(peer);
		assertEquals(1, peer.getHopCount());
		assertEquals("name and info", peer.getInfo());
		ng.close();
		TestClient old = connect(s);
		old.send("PASS "+SPOKE_PASSWORD+" 0210 x|");
		old.send("SERVER "+SPOKE_NAME+" 1 :hop and info");
		old.readCommand("SERVER");
		assertEquals("hop and info", s.getNode().findServer(SPOKE_NAME).getInfo());
		// one parameter is not enough
		TestClient bad = connect(s);
		bad.send("PASS "+NOLINK_PASSWORD+" 0210 x|");
		bad.send("SERVER "+NOLINK_NAME);
		assertTrue(bad.readCommand("ERROR").getLastParam().contains("SERVER"));
	}

	@Test
	void aUserIsIntroducedToALinkWithItsServerAsPrefix() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		register(s, "alice");
		IrcMessage nick = hub.readCommand("NICK");
		assertEquals("irc.example.net", nick.getPrefix().toString(), "ngIRCd refuses a server's NICK without a prefix (D116)");
		assertEquals("alice", nick.getParam(0));
		assertEquals(7, nick.getParamCount());
	}

	@Test
	void aWrongPasswordOrNoPermissionIsRefused() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient wrong = connect(s);
		wrong.send("PASS nope 0210 IRC|");
		wrong.send("SERVER "+HUB_NAME+" 1 1 :x");
		assertTrue(wrong.readCommand("ERROR").getLastParam().contains("password mismatch"));
		assertTrue(wrong.closedByServer());
		TestClient nolink = connect(s);
		nolink.send("PASS "+NOLINK_PASSWORD+" 0210 IRC|");
		nolink.send("SERVER "+NOLINK_NAME+" 1 1 :x");
		assertTrue(nolink.readCommand("ERROR").getLastParam().contains("no permission to link"));
		assertTrue(nolink.closedByServer());
		// a user of the registry that isn't a server's name has no link permission either
		TestClient plain = connect(s);
		plain.send("PASS "+PLAIN_PASSWORD+" 0210 IRC|");
		plain.send("SERVER "+PLAIN_NAME+" 1 1 :x");
		plain.readCommand("ERROR");
		assertEquals(0, s.getNode().getServers().size());
	}

	@Test
	void passMustComeFirstWithItsVersionAndFlags() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient noPass = connect(s);
		noPass.send("SERVER "+HUB_NAME+" 1 1 :x");
		noPass.readCommand("ERROR");
		TestClient shortPass = connect(s);
		shortPass.send("PASS "+HUB_PASSWORD);
		shortPass.send("SERVER "+HUB_NAME+" 1 1 :x");
		shortPass.readCommand("ERROR");
		TestClient badVersion = connect(s);
		badVersion.send("PASS "+HUB_PASSWORD+" abcd IRC|");
		badVersion.send("SERVER "+HUB_NAME+" 1 1 :x");
		badVersion.readCommand("ERROR");
		TestClient badName = connect(s);
		badName.send("PASS "+HUB_PASSWORD+" 0210 IRC|");
		badName.send("SERVER bad,name 1 1 :x");
		badName.readCommand("ERROR");
		assertEquals(0, s.getNode().getServers().size());
	}

	@Test
	void aUserCantBecomeAServer() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		alice.send("PASS "+HUB_PASSWORD+" 0210 IRC|");
		alice.send("SERVER "+HUB_NAME+" 1 1 :x");
		alice.readCommand("462");
		assertEquals(0, s.getNode().getServers().size());
		// and a connection that has sent NICK is a user
		TestClient bob = connect(s);
		bob.send("NICK bob");
		bob.send("PASS "+HUB_PASSWORD+" 0210 IRC|");
		bob.send("SERVER "+HUB_NAME+" 1 1 :x");
		bob.readCommand("462");
	}

	@Test
	void aServerBehindThePeerIsAddedAndSquitTakesItAway() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		hub.send(":leaf.example.net SERVER deep.example.net 3 8 :Deeper");
		sync(hub);
		RemoteServer leaf = s.getNode().findServer("leaf.example.net");
		assertNotNull(leaf);
		assertEquals(2, leaf.getHopCount());
		assertEquals(7, leaf.getToken());
		assertEquals(HUB_NAME, leaf.getParent().getName());
		assertFalse(leaf.isPeer());
		assertEquals("leaf.example.net", s.getNode().findServer("deep.example.net").getParent().getName());
		assertEquals(3, s.getNode().getServers().size());
		// SQUIT of the leaf takes it and what is behind it away; the hub stays
		hub.send(":"+HUB_NAME+" SQUIT leaf.example.net :gone");
		sync(hub);
		assertNull(s.getNode().findServer("leaf.example.net"));
		assertNull(s.getNode().findServer("deep.example.net"));
		assertNotNull(s.getNode().findServer(HUB_NAME));
		// an unknown server is nothing to take away
		hub.send("SQUIT nowhere.example.net :x");
		sync(hub);
		assertEquals(1, s.getNode().getServers().size());
	}

	@Test
	void aServerAlreadyKnownMakesTheConnectionItCameOnClose() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		sync(hub);
		// a second link that says it has the leaf too would make a loop (RFC 2813 section 4.1.2)
		TestClient spoke = connect(s);
		link(spoke, SPOKE_NAME, SPOKE_PASSWORD);
		spoke.send(":"+SPOKE_NAME+" SERVER LEAF.example.net 2 1 :The leaf again");
		spoke.readCommand("ERROR");
		assertTrue(spoke.closedByServer());
		assertNull(s.getNode().findServer(SPOKE_NAME));
		assertNotNull(s.getNode().findServer("leaf.example.net"));
		// this server's own name, and the peer's, count too
		TestClient again = connect(s);
		link(again, SPOKE_NAME, SPOKE_PASSWORD);
		again.send(":"+SPOKE_NAME+" SERVER irc.example.net 2 1 :me");
		again.readCommand("ERROR");
		TestClient twice = connect(s);
		twice.send("PASS "+HUB_PASSWORD+" 0210 IRC|");
		twice.send("SERVER "+HUB_NAME+" 1 1 :the hub again");
		twice.readCommand("ERROR");
		assertEquals(2, s.getNode().getServers().size());
	}

	@Test
	void aTokenIsUniqueOnItsLink() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER one.example.net 2 7 :One");
		hub.send(":"+HUB_NAME+" SERVER two.example.net 2 7 :Two with the same token");
		hub.readCommand("ERROR");
		assertTrue(hub.closedByServer());
		assertEquals(0, s.getNode().getServers().size());
	}

	@Test
	void aMessageFromAnUnknownOriginClosesTheLink() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":stranger.example.net SERVER leaf.example.net 2 7 :x");
		hub.readCommand("ERROR");
		assertEquals(0, s.getNode().getServers().size());
	}

	@Test
	void theServersAreToldOfEachOtherAndOfASplit() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		sync(hub);
		// a second server links: it is told of the hub and the leaf (RFC 2813 section 5.3.2), one hop further
		TestClient spoke = connect(s);
		spoke.send("PASS "+SPOKE_PASSWORD+" 0210 IRC|");
		spoke.send("SERVER "+SPOKE_NAME+" 1 5 :The spoke");
		List<IrcMessage> burst = spoke.readUntil(m -> m.is("SERVER") && m.getParam(0).equals("leaf.example.net"));
		List<IrcMessage> servers = burst.stream().filter(m -> m.is("SERVER")).collect(java.util.stream.Collectors.toList());
		assertEquals(List.of("irc.example.net", HUB_NAME, "leaf.example.net"), servers.stream().map(m -> m.getParam(0)).collect(java.util.stream.Collectors.toList()));
		IrcMessage hubIntro = servers.get(1);
		assertEquals("irc.example.net", hubIntro.getPrefix().getName());
		assertEquals("2", hubIntro.getParam(1));
		IrcMessage leafIntro = servers.get(2);
		assertEquals(HUB_NAME, leafIntro.getPrefix().getName());
		assertEquals("3", leafIntro.getParam(1));
		assertNotNull(s.getNode().findServer(SPOKE_NAME));
		// the hub is told of the spoke, and of a server behind the spoke
		IrcMessage told = hub.readCommand("SERVER");
		assertEquals(List.of(SPOKE_NAME, "2"), told.getParams().subList(0, 2));
		assertEquals("irc.example.net", told.getPrefix().getName());
		spoke.send(":"+SPOKE_NAME+" SERVER tip.example.net 2 9 :The tip");
		IrcMessage tip = hub.readCommand("SERVER");
		assertEquals(List.of("tip.example.net", "3"), tip.getParams().subList(0, 2));
		assertEquals(SPOKE_NAME, tip.getPrefix().getName());
		// the hub's connection ends: everything behind it is announced as gone to the spoke (RFC 2813 section 4.1.6)
		hub.close();
		IrcMessage first = spoke.readCommand("SQUIT");
		IrcMessage second = spoke.readCommand("SQUIT");
		assertEquals(HUB_NAME, first.getParam(0));
		assertEquals("leaf.example.net", second.getParam(0));
		assertEquals("irc.example.net", first.getPrefix().getName());
		assertNull(s.getNode().findServer(HUB_NAME));
		assertNull(s.getNode().findServer("leaf.example.net"));
		assertNotNull(s.getNode().findServer("tip.example.net"));
	}

	@Test
	void breakingALinkNamesThePeerInASquitBeforeTheError() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = connect(s);
		link(hub, HUB_NAME, HUB_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVER leaf.example.net 2 7 :The leaf");
		// a SQUIT of the peer from the peer itself ends the link
		hub.send("SQUIT "+HUB_NAME+" :bye");
		IrcMessage squit = hub.readCommand("SQUIT");
		assertEquals(HUB_NAME, squit.getParam(0));
		hub.readCommand("ERROR");
		assertTrue(hub.closedByServer());
		assertEquals(0, s.getNode().getServers().size());
	}
}
