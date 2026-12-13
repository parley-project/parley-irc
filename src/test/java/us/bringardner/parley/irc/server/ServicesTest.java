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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Services and the operator messages to masks of stage 1 step (c): SERVICE, SQUERY, SERVLIST
 * (decisions D49, D50) and PRIVMSG to $ and # masks (D51)
 */
class ServicesTest extends ServerTestBase {

	private static Properties quickFailures() {
		Properties p = new Properties();
		p.setProperty("parley.irc.loginFailureDelay", "100ms");
		return p;
	}

	/** Register a service named after the registry's admin user, with its password in PASS */
	private TestClient service(IrcServer s, String type) throws IOException {
		TestClient c = connect(s);
		c.send("PASS "+OPER_PASSWORD);
		c.send("SERVICE "+OPER_NAME+" * *.example.net "+type+" 0 :The test service");
		c.readCommand("383");
		c.readCommand("004");
		return c;
	}

	@Test
	void anAdminLoginRegistersAService() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient c = connect(s);
		c.send("PASS "+OPER_PASSWORD);
		c.send("SERVICE "+OPER_NAME+" * * 7 0 :Seven");
		List<IrcMessage> got = c.readUntil(m -> m.is("004"));
		assertEquals("383", got.get(0).getCommand());
		assertEquals("You are service "+OPER_NAME, got.get(0).getLastParam());
		IrcUser u = s.getNode().findUser(OPER_NAME);
		assertTrue(u.isService());
		assertEquals("7", u.getService().getType());
		// not a user: not counted, not in the user list
		assertEquals(0, s.getNode().getUserCount());
		assertEquals(1, s.getNode().getServiceCount());
		assertTrue(s.getNode().getUsers().isEmpty());
		TestClient a = register(s, "alice");
		a.send("LUSERS");
		assertEquals("There are 1 users and 1 services on 1 servers", a.readCommand("251").getLastParam());
		// no channels for a service, no nick change
		c.send("JOIN #talk");
		c.readCommand("484");
		c.send("NICK other");
		c.readCommand("484");
		// registered: a second SERVICE
		c.send("SERVICE x * * 7 0 :x");
		c.readCommand("462");
	}

	@Test
	void aServiceNeedsTheRegistrysAdminLogin() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		// wrong password
		TestClient c = connect(s);
		c.send("PASS nope");
		c.send("SERVICE "+OPER_NAME+" * * 7 0 :x");
		c.readCommand("464");
		// right password, no admin permission
		c = connect(s);
		c.send("PASS "+PLAIN_PASSWORD);
		c.send("SERVICE "+PLAIN_NAME+" * * 7 0 :x");
		c.readCommand("492");
		// no PASS at all
		c = connect(s);
		c.send("SERVICE "+OPER_NAME+" * * 7 0 :x");
		c.readCommand("492");
		// too few parameters, a bad nickname
		c = connect(s);
		c.send("SERVICE "+OPER_NAME+" * *");
		c.readCommand("461");
		c.send("SERVICE 1bad * * 7 0 :x");
		c.readCommand("432");
		assertEquals(0, s.getNode().getServiceCount());
	}

	@Test
	void aServiceCantTakeANicknameInUse() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		register(s, OPER_NAME);
		TestClient c = connect(s);
		c.send("PASS "+OPER_PASSWORD);
		c.send("SERVICE "+OPER_NAME+" * * 7 0 :x");
		c.readCommand("433");
		assertEquals(0, s.getNode().getServiceCount());
	}

	@Test
	void squeryGoesToAService() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient svc = service(s, "7");
		TestClient a = register(s, "alice");
		a.send("SQUERY "+OPER_NAME+" :hello service");
		IrcMessage got = svc.readCommand("SQUERY");
		assertEquals("alice", got.getPrefix().getNickname());
		assertEquals(OPER_NAME, got.getParam(0));
		assertEquals("hello service", got.getParam(1));
		// name@server for this server
		a.send("SQUERY "+OPER_NAME.toUpperCase()+"@irc.example.net :again");
		assertEquals("again", svc.readCommand("SQUERY").getParam(1));
		a.send("SQUERY "+OPER_NAME+"@elsewhere.example.org :x");
		a.readCommand("402");
		a.send("SQUERY nobody :x");
		a.readCommand("408");
		// a user is not a service
		register(s, "bob");
		a.send("SQUERY bob :x");
		a.readCommand("408");
		a.send("SQUERY");
		a.readCommand("411");
		a.send("SQUERY "+OPER_NAME);
		a.readCommand("412");
	}

	@Test
	void servlistListsServices() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		service(s, "7");
		TestClient a = register(s, "alice");
		a.send("SERVLIST");
		List<IrcMessage> got = a.readUntil(m -> m.is("235"));
		assertEquals(2, got.size());
		IrcMessage line = got.get(0);
		assertEquals("234", line.getCommand());
		assertEquals(OPER_NAME, line.getParam(1));
		assertEquals("irc.example.net", line.getParam(2));
		assertEquals("*.example.net", line.getParam(3));
		assertEquals("7", line.getParam(4));
		assertEquals("0", line.getParam(5));
		assertEquals("The test service", line.getParam(6));
		a.send("SERVLIST op* 7");
		assertEquals(2, a.readUntil(m -> m.is("235")).size());
		a.send("SERVLIST op* 8");
		assertEquals(1, a.readUntil(m -> m.is("235")).size());
		a.send("SERVLIST zzz*");
		assertEquals(1, a.readUntil(m -> m.is("235")).size());
	}

	@Test
	void aServiceIsNotListedAsAUser() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		service(s, "7");
		TestClient a = register(s, "alice");
		a.send("WHO *");
		List<IrcMessage> got = a.readUntil(m -> m.is("315"));
		assertTrue(got.stream().noneMatch(m -> m.is("352") && OPER_NAME.equals(m.getParam(5))), got.toString());
	}

	@Test
	void anOperatorMessagesAServerMask() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient op = register(s, "tony");
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		op.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		op.readCommand("381");
		op.send("PRIVMSG $*.example.net :hello all");
		IrcMessage got = a.readCommand("PRIVMSG");
		assertEquals("tony", got.getPrefix().getNickname());
		assertEquals("$*.example.net", got.getParam(0));
		assertEquals("hello all", got.getParam(1));
		assertEquals("hello all", b.readCommand("PRIVMSG").getParam(1));
		// NOTICE too
		op.send("NOTICE $irc.example.net :notice");
		assertEquals("notice", a.readCommand("NOTICE").getParam(1));
		// a mask that isn't this server reaches nobody, and the rules for the top level domain
		op.send("PRIVMSG $*.example.org :nobody");
		op.send("PRIVMSG $irc :x");
		op.readCommand("413");
		op.send("PRIVMSG $irc.* :x");
		op.readCommand("414");
		a.send("PING sync");
		List<IrcMessage> rest = a.readUntil(m -> m.is("PONG"));
		assertTrue(rest.stream().noneMatch(m -> m.is("PRIVMSG")), rest.toString());
	}

	@Test
	void anOperatorMessagesAHostMask() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient op = register(s, "tony");
		TestClient a = register(s, "alice");
		op.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		op.readCommand("381");
		op.send("PRIVMSG #*.0.0.1 :to a host");
		IrcMessage got = a.readCommand("PRIVMSG");
		assertEquals("#*.0.0.1", got.getParam(0));
		assertEquals("to a host", got.getParam(1));
		// no wildcard in the top level domain
		op.send("PRIVMSG #127.0.0.* :x");
		op.readCommand("414");
		// a mask that matches no host reaches nobody
		op.send("PRIVMSG #*.example.org :x");
		a.send("PING sync");
		List<IrcMessage> rest = a.readUntil(m -> m.is("PONG"));
		assertTrue(rest.stream().noneMatch(m -> m.is("PRIVMSG")), rest.toString());
	}

	@Test
	void aChannelWinsOverAHostMask() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient op = register(s, "tony");
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		op.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		op.readCommand("381");
		op.send("JOIN #a.b");
		op.readCommand("366");
		a.send("JOIN #a.b");
		a.readCommand("366");
		op.send("PRIVMSG #a.b :channel only");
		IrcMessage got = a.readCommand("PRIVMSG");
		assertEquals("#a.b", got.getParam(0));
		assertEquals("channel only", got.getParam(1));
		b.send("PING sync");
		List<IrcMessage> rest = b.readUntil(m -> m.is("PONG"));
		assertTrue(rest.stream().noneMatch(m -> m.is("PRIVMSG")), rest.toString());
	}

	@Test
	void masksAreForOperators() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		a.send("PRIVMSG $*.example.net :x");
		a.readCommand("481");
		// a # target with a '.' is a channel for anyone who isn't an operator
		a.send("PRIVMSG #127.0.0.* :x");
		a.readCommand("401");
		// NOTICE gets no reply
		a.send("NOTICE $*.example.net :x");
		a.send("PING sync");
		List<IrcMessage> got = a.readUntil(m -> m.is("PONG"));
		assertTrue(got.stream().noneMatch(m -> m.is("481")), got.toString());
		b.send("PING sync");
		got = b.readUntil(m -> m.is("PONG"));
		assertTrue(got.stream().noneMatch(m -> m.is("PRIVMSG") || m.is("NOTICE")), got.toString());
		assertFalse(s.getNode().findUser("alice").isOperator());
		assertNotNull(s.getNode().findUser("bob"));
	}
}
