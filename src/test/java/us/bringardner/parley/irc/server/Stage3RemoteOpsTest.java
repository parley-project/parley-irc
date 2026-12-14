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
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3: CONNECT and SQUIT for a server that is not this one (RFC 2812 sections 3.4.7 and 3.1.8; decision D94).
 */
class Stage3RemoteOpsTest extends ServerTestBase {

	private TestClient server(IrcServer s, String name, String password) throws IOException {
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

	private static void await(BooleanSupplier condition) throws InterruptedException {
		for (int i = 0; i < 400 && !condition.getAsBoolean(); i++) {
			Thread.sleep(25);
		}
		assertTrue(condition.getAsBoolean(), "timed out");
	}

	private TestClient oper(IrcServer s) throws IOException {
		TestClient c = register(s, "boss");
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		c.readCommand("381");
		return c;
	}

	/** A user of the other server that is an operator */
	private void remoteOperator(TestClient hub) throws IOException {
		hub.send("NICK op 1 opu op.example.org 1 +o :Op");
		sync(hub);
	}

	@Test
	void aConnectForAnotherServerIsSentOnToIt() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient boss = oper(s);
		boss.send("CONNECT far.example.net 6667 hub*");
		IrcMessage m = hub.readCommand("CONNECT");
		assertEquals("boss", m.getPrefix().toString());
		assertEquals(List.of("far.example.net", "6667", "hub*"), m.getParams());
		assertTrue(boss.readCommand("NOTICE").getLastParam().contains(HUB_NAME));
		// a mask that matches this server is this server's own business: it is not a server it can dial
		boss.send("CONNECT far.example.net 6667 irc.*");
		boss.readCommand("402");
		// and one that matches none
		boss.send("CONNECT far.example.net 6667 nothing.*");
		boss.readCommand("402");
	}

	@Test
	void aRemoteConnectIsToldInAWallopsAndAnsweredToTheOperator() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient alice = register(s, "alice");
		alice.send("MODE alice +w");
		alice.readCommand("MODE");
		remoteOperator(hub);
		hub.send(":op CONNECT far.example.net 6667 irc.example.net");
		IrcMessage wall = alice.readCommand("WALLOPS");
		assertTrue(wall.getLastParam().contains("far.example.net"));
		assertTrue(wall.getLastParam().contains("op"));
		// there is no link of that name here
		IrcMessage answer = hub.readCommand("NOTICE");
		assertEquals("op", answer.getParam(0));
		assertEquals(s.getNode().getName(), answer.getPrefix().toString());
		assertTrue(answer.getLastParam().contains("far.example.net"));
	}

	@Test
	void aRemoteConnectFromAUserWhoIsNotAnOperatorIsIgnored() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient alice = register(s, "alice");
		alice.send("MODE alice +w");
		alice.readCommand("MODE");
		hub.send("NICK pleb 1 plebu pleb.example.org 1 + :Pleb");
		hub.send(":pleb CONNECT far.example.net 6667 irc.example.net");
		sync(hub);
		alice.send("PING sync");
		assertFalse(alice.readUntil(m -> m.is("PONG")).stream().anyMatch(m -> m.is("WALLOPS")));
	}

	@Test
	void aRemoteConnectIsPassedOnTowardTheServerItNames() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient spoke = server(s, SPOKE_NAME, SPOKE_PASSWORD);
		remoteOperator(hub);
		sync(spoke);
		hub.send(":op CONNECT far.example.net 6667 spoke*");
		IrcMessage m = spoke.readCommand("CONNECT");
		assertEquals("op", m.getPrefix().toString());
		assertEquals("spoke*", m.getParam(2));
	}

	@Test
	void aSquitForAServerBeyondALinkIsSentOnToIt() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient spoke = server(s, SPOKE_NAME, SPOKE_PASSWORD);
		spoke.send(":"+SPOKE_NAME+" SERVER LEAF.example.net 2 2 :The leaf");
		sync(spoke);
		TestClient boss = oper(s);
		boss.send("SQUIT LEAF.example.net :Bad link");
		IrcMessage m = spoke.readCommand("SQUIT");
		assertEquals("boss", m.getPrefix().toString());
		assertEquals(List.of("LEAF.example.net", "Bad link"), m.getParams());
		// the link between is not touched
		assertNotNull(s.getNode().findServer(SPOKE_NAME));
		assertTrue(boss.readCommand("NOTICE").getLastParam().contains("LEAF.example.net"));
	}

	@Test
	void aSquitNamingThisServerBreaksTheLinkItCameOnAndSaysWhyInAWallops() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient alice = register(s, "alice");
		alice.send("MODE alice +w");
		alice.readCommand("MODE");
		remoteOperator(hub);
		hub.send(":op SQUIT irc.example.net :Too slow");
		IrcMessage wall = alice.readCommand("WALLOPS");
		assertTrue(wall.getLastParam().contains("Too slow"));
		await(() -> s.getNode().findServer(HUB_NAME) == null && s.getNode().findUser("op") == null);
		assertNull(s.getNode().findUser("op"));
	}

	@Test
	void aSquitFromAUserWhoIsNotAnOperatorDoesNothing() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		hub.send("NICK pleb 1 plebu pleb.example.org 1 + :Pleb");
		hub.send(":pleb SQUIT irc.example.net :Hello");
		sync(hub);
		assertNotNull(s.getNode().findServer(HUB_NAME));
	}

	@Test
	void aSquitIsPassedOnTowardTheServerItNames() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient spoke = server(s, SPOKE_NAME, SPOKE_PASSWORD);
		remoteOperator(hub);
		sync(spoke);
		hub.send(":op SQUIT "+SPOKE_NAME+" :Away with you");
		IrcMessage m = spoke.readCommand("SQUIT");
		assertEquals("op", m.getPrefix().toString());
		assertEquals(SPOKE_NAME, m.getParam(0));
	}

	@Test
	void aNoticeFromAServerToAUserIsDelivered() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = server(s, HUB_NAME, HUB_PASSWORD);
		TestClient alice = register(s, "alice");
		sync(hub);
		hub.send(":"+HUB_NAME+" NOTICE alice :Hello from afar");
		IrcMessage m = alice.readCommand("NOTICE");
		assertEquals(HUB_NAME, m.getPrefix().toString());
		assertEquals("Hello from afar", m.getLastParam());
	}
}
