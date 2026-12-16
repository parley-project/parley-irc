/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.net.server.ListenerInfo;

/** An IRC server on the hub can listen on more than one port, and its clients are one node's clients */
class HubListenersTest extends ServerTestBase {

	private IrcServer startOn(String... extraListeners) throws IOException {
		IrcServer s = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);
		s.setUserRegistry(registry());
		s.setNode(new IrcNode(nodeSettings()));
		for (String name : extraListeners) {
			s.addListener(name, 0, null, false);
		}
		servers.add(s);
		s.startAndWait(5000);
		return s;
	}

	@Test
	void clientsOnTwoPortsMeetInOneNode() throws IOException {
		IrcServer s = startOn("second");
		List<ListenerInfo> listeners = s.getListenerInfo();
		assertEquals(2, listeners.size());
		int p1 = listeners.get(0).getPort();
		int p2 = listeners.get(1).getPort();
		assertNotEquals(p1, p2);
		assertTrue(listeners.get(0).isOpen() && listeners.get(1).isOpen());

		TestClient a = new TestClient(p1);
		clients.add(a);
		TestClient b = new TestClient(p2);
		clients.add(b);
		for (TestClient c : new TestClient[] {a, b}) {
			String nick = c == a ? "ann" : "bob";
			c.send("NICK "+nick);
			c.send("USER "+nick+" 0 * :Test "+nick);
			c.readUntil(m -> m.is("376") || m.is("422"));
		}
		a.send("PRIVMSG bob :hello from the first port");
		IrcMessage m = b.readCommand("PRIVMSG");
		assertEquals("hello from the first port", m.getLastParam());
		assertEquals(2, s.getNode().getUserCount());
	}

	@Test
	void aConnectionThatEndsLeavesTheNode() throws IOException {
		IrcServer s = startOn();
		TestClient a = register(s, "ann");
		assertEquals(1, s.getNode().getUserCount());
		a.send("QUIT :bye");
		a.readCommand("ERROR");
		assertTrue(a.closedByServer());
		long end = System.currentTimeMillis()+2000;
		while( s.getNode().getUserCount() != 0 && System.currentTimeMillis() < end ) {
			sleep(10);
		}
		assertEquals(0, s.getNode().getUserCount());
	}

	@Test
	void aQuietClientIsPingedNotDropped() throws IOException {
		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_PING_INTERVAL, "1s");
		p.setProperty(IrcNode.PROPERTY_PING_TIMEOUT, "5s");
		IrcServer s = start(p);
		TestClient c = register(s, "ann");
		// two quiet intervals: each is a PING, and the client is still there while the PONG is pending
		c.readCommand("PING");
		c.send("PONG irc.example.net");
		c.readCommand("PING");
		assertTrue(s.getNode().findUser("ann") != null);
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
