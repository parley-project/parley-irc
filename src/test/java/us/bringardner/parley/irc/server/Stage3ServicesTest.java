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
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 3 services across links: SERVICE between servers (RFC 2813 section 4.1.4), its place in the burst
 * (section 5.3.2), the distribution mask, and SQUERY to a service of another server (decision D93).
 */
class Stage3ServicesTest extends ServerTestBase {

	private TestClient server(IrcServer s, String name, String password) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+password+" 0210 IRC|test");
		c.send("SERVER "+name+" 1 1 :A test server");
		c.readCommand("SERVER");
		return c;
	}

	private TestClient hub(IrcServer s) throws IOException {
		return server(s, HUB_NAME, HUB_PASSWORD);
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

	private TestClient localService(IrcServer s, String distribution) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+OPER_PASSWORD);
		c.send("SERVICE "+OPER_NAME+" * "+distribution+" 7 0 :The test service");
		c.readCommand("383");
		c.readCommand("004");
		return c;
	}

	@Test
	void aServiceOfTheOtherServerIsKnownListedAndCounted() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send(":"+HUB_NAME+" SERVICE dict 1 * 7 1 :A dictionary");
		sync(hub);
		IrcUser dict = s.getNode().findUser("dict");
		assertTrue(dict instanceof RemoteUser);
		assertTrue(dict.isService());
		assertEquals("7", dict.getService().getType());
		assertEquals(HUB_NAME, dict.getServerName("x"));
		assertEquals(1, s.getNode().getServiceCount());
		assertEquals(0, s.getNode().getUserCount());
		TestClient alice = register(s, "alice");
		alice.send("SERVLIST");
		IrcMessage list = alice.readCommand("234");
		assertEquals(List.of("alice", "dict", HUB_NAME, "*", "7", "1", "A dictionary"), list.getParams());
		// its nickname is taken
		TestClient other = connect(s);
		other.send("NICK dict");
		other.readCommand("433");
	}

	@Test
	void aServiceOfThisServerIsToldToTheLinkAsAServiceAndNotAsAUser() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient hub = hub(s);
		TestClient svc = localService(s, "*");
		IrcMessage m = sync(hub).stream().filter(x -> x.is("SERVICE")).findFirst().get();
		assertEquals(List.of(OPER_NAME, "1", "*", "7", "1", "The test service"), m.getParams());
		// and the burst of a link that comes later has it too, after the servers and the users
		TestClient spoke = server(s, SPOKE_NAME, SPOKE_PASSWORD);
		IrcMessage burst = sync(spoke).stream().filter(x -> x.is("SERVICE")).findFirst().get();
		assertEquals(OPER_NAME, burst.getParam(0));
		assertNotNull(svc);
	}

	@Test
	void theDistributionMaskKeepsAServiceFromServersItDoesNotMatch() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient hub = hub(s);
		TestClient svc = localService(s, "*.fr");
		assertFalse(sync(hub).stream().anyMatch(m -> m.is("SERVICE")));
		assertNotNull(s.getNode().findUser(OPER_NAME));
		assertNotNull(svc);
	}

	@Test
	void aServiceIsPassedOnOnlyToServersItsMaskMatches() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		TestClient spoke = server(s, SPOKE_NAME, SPOKE_PASSWORD);
		hub.send(":"+HUB_NAME+" SERVICE open 1 * 7 1 :Everywhere");
		hub.send(":"+HUB_NAME+" SERVICE hubonly 1 hub* 7 1 :Not past the hub");
		hub.send(":"+HUB_NAME+" SERVICE mine 1 *.example.net 7 1 :On the example net");
		sync(hub);
		List<IrcMessage> got = sync(spoke);
		assertTrue(got.stream().anyMatch(m -> m.is("SERVICE") && m.getParam(0).equals("open") && m.getParam(4).equals("2")));
		assertTrue(got.stream().anyMatch(m -> m.is("SERVICE") && m.getParam(0).equals("mine")));
		assertFalse(got.stream().anyMatch(m -> m.is("SERVICE") && m.getParam(0).equals("hubonly")));
		// this server still knows the one it was sent
		assertNotNull(s.getNode().findUser("hubonly"));
	}

	@Test
	void aUserCanSqueryAServiceOfAnotherServer() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send(":"+HUB_NAME+" SERVICE dict 1 * 7 1 :A dictionary");
		sync(hub);
		TestClient alice = register(s, "alice");
		sync(hub);
		alice.send("SQUERY dict :define cat");
		IrcMessage m = hub.readCommand("SQUERY");
		assertEquals("alice", m.getPrefix().toString());
		assertEquals(List.of("dict", "define cat"), m.getParams());
		// with the server named, and with a wrong one
		alice.send("SQUERY dict@"+HUB_NAME+" :define dog");
		assertEquals("define dog", hub.readCommand("SQUERY").getLastParam());
		alice.send("SQUERY dict@"+SPOKE_NAME+" :define dog");
		alice.readCommand("402");
	}

	@Test
	void aUserOfAnotherServerCanSqueryAServiceOfThisOne() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient hub = hub(s);
		TestClient svc = localService(s, "*");
		hub.send("NICK bob 1 bobu bob.example.org 1 + :Bob");
		hub.send(":bob SQUERY "+OPER_NAME+" :hello service");
		IrcMessage m = svc.readCommand("SQUERY");
		assertTrue(m.getPrefix().toString().startsWith("bob"));
		assertEquals("hello service", m.getParam(1));
		// to something that is not a service
		hub.send(":bob SQUERY nobody :hello");
		IrcMessage none = hub.readCommand("408");
		assertEquals("bob", none.getParam(0));
	}

	@Test
	void aServiceIsGoneWhenItQuitsAndWhenItsLinkIs() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		hub.send(":"+HUB_NAME+" SERVICE dict 1 * 7 1 :A dictionary");
		hub.send(":"+HUB_NAME+" SERVICE thes 1 * 7 1 :A thesaurus");
		sync(hub);
		hub.send(":dict QUIT :gone");
		sync(hub);
		assertNull(s.getNode().findUser("dict"));
		assertNotNull(s.getNode().findUser("thes"));
		hub.close();
		await(() -> s.getNode().findUser("thes") == null);
	}

	@Test
	void aNicknameInUseIsACollision() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient hub = hub(s);
		TestClient alice = register(s, "alice");
		sync(hub);
		hub.send(":"+HUB_NAME+" SERVICE alice 1 * 7 1 :Same name");
		sync(hub);
		assertNull(s.getNode().findUser("alice"));
		assertNotNull(alice);
	}

	private static Properties quickFailures() {
		Properties p = new Properties();
		p.setProperty("parley.irc.loginFailureDelay", "100ms");
		return p;
	}
}
