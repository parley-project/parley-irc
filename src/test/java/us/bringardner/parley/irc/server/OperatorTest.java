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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/** The operator commands of stage 1 step (c): OPER and KILL (decision D48) */
class OperatorTest extends ServerTestBase {

	private static Properties quickFailures() {
		Properties p = new Properties();
		// the framework's settings: a short hold after a wrong password
		p.setProperty("parley.irc.loginFailureDelay", "100ms");
		return p;
	}

	@Test
	void operMakesAnOperatorWhenTheRegistryAllowsIt() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient c = register(s, "tony");
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		List<IrcMessage> got = c.readUntil(m -> m.is("MODE"));
		assertEquals("You are now an IRC operator", got.get(0).getLastParam());
		assertEquals("381", got.get(0).getCommand());
		IrcMessage mode = got.get(1);
		assertEquals("tony", mode.getParam(0));
		assertEquals("+o", mode.getParam(1));
		assertTrue(s.getNode().findUser("tony").isOperator());
		assertEquals(1, s.getNode().getOperatorCount());
		c.send("MODE tony");
		assertEquals("+o", c.readCommand("221").getParam(1));
		// again: the reply, but no new MODE
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		c.readCommand("381");
		c.send("PING sync");
		got = c.readUntil(m -> m.is("PONG"));
		assertTrue(got.stream().noneMatch(m -> m.is("MODE")), got.toString());
	}

	@Test
	void operRefusesWhatTheRegistryRefuses() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient c = register(s, "tony");
		c.send("OPER "+OPER_NAME);
		c.readCommand("461");
		c.send("OPER");
		c.readCommand("461");
		// a wrong password and a name nobody has: 464
		c.send("OPER "+OPER_NAME+" wrong");
		assertEquals("Password incorrect", c.readCommand("464").getLastParam());
		c.send("OPER nobody "+OPER_PASSWORD);
		c.readCommand("464");
		// the right password of a user without the admin permission: 491
		c.send("OPER "+PLAIN_NAME+" "+PLAIN_PASSWORD);
		c.readCommand("491");
		assertFalse(s.getNode().findUser("tony").isOperator());
		assertEquals(0, s.getNode().getOperatorCount());
	}

	@Test
	void tooManyFailedOpersCloseTheLink() throws IOException {
		Properties p = quickFailures();
		p.setProperty("parley.irc.maxLoginAttempts", "2");
		IrcServer s = start(new IrcNode(nodeSettings()), p);
		TestClient c = register(s, "tony");
		c.send("OPER "+OPER_NAME+" wrong");
		c.readCommand("464");
		c.send("OPER "+OPER_NAME+" wrong");
		c.readCommand("464");
		IrcMessage error = c.readCommand("ERROR");
		assertTrue(error.getLastParam().contains("Too many failed OPER attempts"), error.toLine());
		assertTrue(c.closedByServer());
	}

	/** Decision T69: without a user registry the server starts, with no operators */
	@Test
	void aServerWithoutAUserRegistryStartsAndRefusesOper() throws IOException {
		withRegistry = false;
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient c = register(s, "tony");
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		IrcMessage refused = c.readCommand("491");
		assertEquals("No O-lines for your host", refused.getLastParam());
		assertFalse(s.getNode().findUser("tony").isOperator());
		assertEquals(0, s.getNode().getOperatorCount());
		// and the server goes on working
		c.send("PING sync");
		c.readCommand("PONG");
	}

	@Test
	void killNeedsAnOperator() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient a = register(s, "alice");
		register(s, "bob");
		a.send("KILL bob :go away");
		a.readCommand("481");
		a.send("KILL bob");
		a.readCommand("461");
		a.send("KILL");
		a.readCommand("461");
		assertTrue(s.getNode().findUser("bob") != null);
	}

	@Test
	void killEndsTheLinkAndTellsTheChannel() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient op = register(s, "tony");
		TestClient bob = register(s, "bob");
		TestClient carol = register(s, "carol");
		bob.send("JOIN #talk");
		bob.readCommand("366");
		carol.send("JOIN #talk");
		carol.readCommand("366");
		op.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		op.readCommand("381");

		op.send("KILL nobody :x");
		op.readCommand("401");
		op.send("KILL irc.example.net :x");
		op.readCommand("483");

		op.send("KILL BOB :spamming");
		IrcMessage kill = bob.readCommand("KILL");
		assertEquals("tony", kill.getPrefix().getNickname());
		assertEquals("bob", kill.getParam(0));
		assertEquals("irc.example.net!tony (spamming)", kill.getParam(1));
		IrcMessage error = bob.readCommand("ERROR");
		assertEquals("Closing Link: 127.0.0.1 (Killed (tony (spamming)))", error.getLastParam());
		assertTrue(bob.closedByServer());
		IrcMessage quit = carol.readCommand("QUIT");
		assertEquals("bob", quit.getPrefix().getNickname());
		assertEquals("Killed (tony (spamming))", quit.getParam(0));
		assertEquals(null, s.getNode().findUser("bob"));
		// the nickname is free again
		register(s, "bob");
	}

	@Test
	void anOperatorCanKillThemselves() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient op = register(s, "tony");
		op.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		op.readCommand("381");
		op.send("KILL tony :bye");
		op.readCommand("KILL");
		op.readCommand("ERROR");
		assertTrue(op.closedByServer());
	}

	@Test
	void operCommandsNeedRegistration() throws IOException {
		IrcServer s = start(new IrcNode(nodeSettings()), quickFailures());
		TestClient c = connect(s);
		c.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		assertEquals("451", c.read().getCommand());
		c.send("KILL bob :x");
		assertEquals("451", c.read().getCommand());
	}
}
