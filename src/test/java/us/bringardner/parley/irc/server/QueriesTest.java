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
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/** The query commands of stage 1 step (c): AWAY, ISON, USERHOST, WHO, WHOIS, WHOWAS, VERSION, TIME, ADMIN, INFO, STATS, WALLOPS */
class QueriesTest extends ServerTestBase {

	// Read replies up to (and including) the first one with this code
	private static List<IrcMessage> upTo(TestClient c, String code) throws IOException {
		return c.readUntil(m -> m.is(code));
	}

	private static List<IrcMessage> only(List<IrcMessage> got, String code) {
		return got.stream().filter(m -> m.is(code)).collect(Collectors.toList());
	}

	/** Make sure the server has handled everything sent before, by PING and the PONG */
	private static List<IrcMessage> sync(TestClient c) throws IOException {
		c.send("PING sync");
		return c.readUntil(m -> m.is("PONG"));
	}

	@Test
	void awayIsAnsweredToSenders() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");

		b.send("AWAY :out to lunch");
		assertEquals("You have been marked as being away", b.readCommand("306").getLastParam());
		assertTrue(s.getNode().findUser("bob").hasMode('a'));
		assertEquals("+a", s.getNode().findUser("bob").getModes());

		a.send("PRIVMSG bob :hello");
		IrcMessage away = a.readCommand("301");
		assertEquals("bob", away.getParam(1));
		assertEquals("out to lunch", away.getParam(2));
		// bob still got the message
		assertEquals("hello", b.readCommand("PRIVMSG").getParam(1));
		// NOTICE gets no reply (RFC 2812 section 3.3.2)
		a.send("NOTICE bob :fyi");
		List<IrcMessage> got = sync(a);
		assertTrue(only(got, "301").isEmpty(), got.toString());

		b.send("AWAY");
		assertEquals("You are no longer marked as being away", b.readCommand("305").getLastParam());
		assertFalse(s.getNode().findUser("bob").hasMode('a'));
		a.send("PRIVMSG bob :again");
		got = sync(a);
		assertTrue(only(got, "301").isEmpty(), got.toString());
	}

	@Test
	void isonAndUserhost() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		register(s, "bob");
		TestClient c = register(s, "carol");
		s.getNode().findUser("carol").setMode('o');
		s.getNode().findUser("bob").setAway("x");

		a.send("ISON");
		a.readCommand("461");
		a.send("ISON bob nobody CAROL");
		assertEquals("bob carol", a.readCommand("303").getLastParam());
		a.send("ISON :bob alice");
		assertEquals("bob alice", a.readCommand("303").getLastParam());
		a.send("ISON nobody");
		assertEquals("", a.readCommand("303").getLastParam());

		a.send("USERHOST");
		a.readCommand("461");
		a.send("USERHOST alice bob carol nobody");
		assertEquals("alice=+alice@127.0.0.1 bob=-bob@127.0.0.1 carol*=+carol@127.0.0.1", a.readCommand("302").getLastParam());
		// no more than five
		a.send("USERHOST a1 a2 a3 a4 a5 alice");
		assertEquals("", a.readCommand("302").getLastParam());
		c.send("QUIT");
	}

	@Test
	void whoListsChannelsAndMasks() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		TestClient c = register(s, "carol");
		a.send("JOIN #talk");
		a.readCommand("366");
		b.send("JOIN #talk");
		b.readCommand("366");
		// carol is on no channel; dave is invisible and on none
		TestClient d = register(s, "dave");
		d.send("MODE dave +i");
		d.readCommand("MODE");

		a.send("WHO #talk");
		List<IrcMessage> got = upTo(a, "315");
		List<IrcMessage> replies = only(got, "352");
		assertEquals(2, replies.size(), got.toString());
		IrcMessage first = replies.get(0);
		assertEquals("#talk", first.getParam(1));
		assertEquals("alice", first.getParam(2));
		assertEquals("127.0.0.1", first.getParam(3));
		assertEquals("irc.example.net", first.getParam(4));
		assertEquals("alice", first.getParam(5));
		assertEquals("H@", first.getParam(6));
		assertEquals("0 Test alice", first.getParam(7));
		assertEquals("H", replies.get(1).getParam(6));
		assertEquals("#talk", got.get(got.size()-1).getParam(1));
		assertEquals("End of WHO list", got.get(got.size()-1).getLastParam());

		// a mask on nicknames; no channel shown for carol
		a.send("WHO car*");
		got = upTo(a, "315");
		replies = only(got, "352");
		assertEquals(1, replies.size(), got.toString());
		assertEquals("*", replies.get(0).getParam(1));
		assertEquals("carol", replies.get(0).getParam(5));

		// everyone visible: dave is invisible and shares no channel with alice
		a.send("WHO");
		got = upTo(a, "315");
		assertEquals(3, only(got, "352").size(), got.toString());
		a.send("WHO 0");
		got = upTo(a, "315");
		assertEquals(3, only(got, "352").size(), got.toString());
		// invisible, but asked for by the user themselves
		d.send("WHO dave");
		got = upTo(d, "315");
		assertEquals(1, only(got, "352").size(), got.toString());

		// the operators-only flag, and away users shown as G
		s.getNode().findUser("carol").setMode('o');
		s.getNode().findUser("bob").setAway("x");
		a.send("WHO * o");
		got = upTo(a, "315");
		replies = only(got, "352");
		assertEquals(1, replies.size(), got.toString());
		assertEquals("H*", replies.get(0).getParam(6));
		a.send("WHO bob");
		assertEquals("G", only(upTo(a, "315"), "352").get(0).getParam(6).substring(0, 1));

		// a name nobody has: only the end
		a.send("WHO nobody");
		got = upTo(a, "315");
		assertTrue(only(got, "352").isEmpty(), got.toString());
	}

	@Test
	void whois() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		a.send("JOIN #open");
		a.readCommand("366");
		b.send("JOIN #open");
		b.readCommand("366");
		b.send("JOIN #hidden");
		b.readCommand("366");
		b.send("MODE #hidden +s");
		b.readCommand("MODE");
		s.getNode().findUser("bob").setMode('o');
		s.getNode().findUser("bob").setAway("brb");

		// alice has bob's JOIN waiting
		sync(a);
		a.send("WHOIS bob");
		List<IrcMessage> got = upTo(a, "318");
		assertEquals("311", got.get(0).getCommand());
		assertEquals("bob", got.get(0).getParam(1));
		assertEquals("bob", got.get(0).getParam(2));
		assertEquals("127.0.0.1", got.get(0).getParam(3));
		assertEquals("*", got.get(0).getParam(4));
		assertEquals("Test bob", got.get(0).getParam(5));
		// bob's own channels as alice may see them: not the secret one; bob is no op in #open
		List<IrcMessage> channels = only(got, "319");
		assertEquals(1, channels.size(), got.toString());
		assertFalse(channels.get(0).getParam(2).contains("#hidden"), got.toString());
		assertTrue(channels.get(0).getParam(2).contains("#open"), got.toString());
		IrcMessage server = only(got, "312").get(0);
		assertEquals("irc.example.net", server.getParam(2));
		assertEquals("is an IRC operator", only(got, "313").get(0).getLastParam());
		IrcMessage awayMsg = only(got, "301").get(0);
		assertEquals("brb", awayMsg.getParam(2));
		IrcMessage idle = only(got, "317").get(0);
		assertTrue(Long.parseLong(idle.getParam(2)) >= 0);
		assertTrue(Long.parseLong(idle.getParam(3)) > 0);
		assertEquals("End of WHOIS list", got.get(got.size()-1).getLastParam());

		// a member of the secret channel sees it
		b.send("WHOIS bob");
		got = upTo(b, "318");
		assertTrue(only(got, "319").get(0).getParam(2).contains("#hidden"), got.toString());

		// no such nick still ends the list; several masks; the server as target
		a.send("WHOIS nobody,bob");
		got = upTo(a, "318");
		assertEquals("nobody", got.get(0).getParam(1));
		assertEquals("401", got.get(0).getCommand());
		assertEquals("nobody", got.get(1).getParam(1));
		got = upTo(a, "318");
		assertEquals("311", got.get(0).getCommand());
		a.send("WHOIS irc.example.net bob");
		assertEquals("311", upTo(a, "318").get(0).getCommand());
		a.send("WHOIS elsewhere.example.org bob");
		a.readCommand("402");
		a.send("WHOIS");
		a.readCommand("431");

		// a wildcard finds only visible users
		TestClient d = register(s, "bobby");
		d.send("MODE bobby +i");
		d.readCommand("MODE");
		a.send("WHOIS bob*");
		got = upTo(a, "318");
		assertEquals(1, only(got, "311").size(), got.toString());
		a.send("WHOIS bobby");
		assertEquals(1, only(upTo(a, "318"), "311").size());
	}

	@Test
	void whowas() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		b.send("NICK robert");
		b.readCommand("NICK");
		TestClient c = register(s, "carol");
		c.send("QUIT :bye");
		c.readCommand("ERROR");
		long end = System.currentTimeMillis()+5000;
		while( s.getNode().findUser("carol") != null && System.currentTimeMillis() < end ) {
			Thread.sleep(20);
		}

		a.send("WHOWAS bob");
		List<IrcMessage> got = upTo(a, "369");
		assertEquals("314", got.get(0).getCommand());
		assertEquals("bob", got.get(0).getParam(1));
		assertEquals("bob", got.get(0).getParam(2));
		assertEquals("127.0.0.1", got.get(0).getParam(3));
		assertEquals("Test bob", got.get(0).getParam(5));
		assertEquals("312", got.get(1).getCommand());
		assertEquals("End of WHOWAS", got.get(2).getLastParam());
		a.send("WHOWAS CAROL");
		got = upTo(a, "369");
		assertEquals("314", got.get(0).getCommand());

		a.send("WHOWAS nobody");
		got = upTo(a, "369");
		assertEquals("406", got.get(0).getCommand());
		a.send("WHOWAS");
		a.readCommand("431");
		a.send("WHOWAS bob 1 other.example.org");
		a.readCommand("402");

		// the newest first, and a count
		TestClient d = register(s, "dave");
		d.send("QUIT");
		d.readCommand("ERROR");
		TestClient d2 = register(s, "dave");
		d2.send("QUIT");
		d2.readCommand("ERROR");
		end = System.currentTimeMillis()+5000;
		while( s.getNode().history("dave", 0).size() < 2 && System.currentTimeMillis() < end ) {
			Thread.sleep(20);
		}
		a.send("WHOWAS dave");
		assertEquals(2, only(upTo(a, "369"), "314").size());
		a.send("WHOWAS dave 1");
		assertEquals(1, only(upTo(a, "369"), "314").size());
		a.send("WHOWAS dave -1");
		assertEquals(2, only(upTo(a, "369"), "314").size());
	}

	@Test
	void whowasKeepsOnlyWhatTheSettingAllows() throws Exception {
		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_WHOWAS_SIZE, "2");
		IrcServer s = start(p);
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		b.send("NICK b1");
		b.readCommand("NICK");
		b.send("NICK b2");
		b.readCommand("NICK");
		b.send("NICK b3");
		b.readCommand("NICK");
		a.send("WHOWAS bob");
		assertEquals("406", upTo(a, "369").get(0).getCommand());
		a.send("WHOWAS b2");
		assertEquals("314", upTo(a, "369").get(0).getCommand());

		Properties off = nodeSettings();
		off.setProperty(IrcNode.PROPERTY_WHOWAS_SIZE, "0");
		IrcNode node = new IrcNode(off);
		node.remember("x", "x", "h", "X");
		assertTrue(node.history("x", 0).isEmpty());
	}

	@Test
	void versionTimeInfoStats() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");

		a.send("VERSION");
		List<IrcMessage> got = upTo(a, "005");
		IrcMessage version = only(got, "351").get(0);
		assertEquals(s.getNode().getVersion()+".0", version.getParam(1));
		assertEquals("irc.example.net", version.getParam(2));
		a.send("VERSION other.example.org");
		a.readCommand("402");

		a.send("TIME");
		IrcMessage time = a.readCommand("391");
		assertEquals("irc.example.net", time.getParam(1));
		assertTrue(time.getParam(2).matches("\\w+ \\w+ \\d+ \\d{4} -- \\d\\d:\\d\\d:\\d\\d [+-]\\d\\d:\\d\\d|\\w+ \\w+ \\d+ \\d{4} -- \\d\\d:\\d\\d:\\d\\d Z"), time.toLine());
		a.send("TIME x.example.org");
		a.readCommand("402");

		a.send("INFO");
		got = upTo(a, "374");
		assertTrue(only(got, "371").size() >= 3, got.toString());
		assertEquals(s.getNode().getVersion(), only(got, "371").get(0).getLastParam());

		a.send("STATS u");
		got = upTo(a, "219");
		assertTrue(only(got, "242").get(0).getLastParam().startsWith("Server Up 0 days 0:00:"), got.toString());
		assertEquals("u", got.get(got.size()-1).getParam(1));
		// STATS m counts what clients have used
		a.send("STATS m");
		got = upTo(a, "219");
		boolean sawVersion = false;
		for (IrcMessage m : only(got, "212")) {
			if( m.getParam(1).equals("VERSION") ) {
				sawVersion = true;
				assertEquals("2", m.getParam(2));
				assertTrue(Integer.parseInt(m.getParam(3)) > 0);
				assertEquals("0", m.getParam(4));
			}
		}
		assertTrue(sawVersion, got.toString());
		// letters this server has nothing for, none given, and the target
		a.send("STATS z");
		assertEquals("z", upTo(a, "219").get(0).getParam(1));
		a.send("STATS");
		assertEquals("*", upTo(a, "219").get(0).getParam(1));
		a.send("STATS m other.example.org");
		a.readCommand("402");
	}

	@Test
	void versionWithBounceSendsNoIsupport() throws IOException {
		Properties settings = new Properties();
		settings.setProperty(IrcServer.PROPERTY_PREFIX+"."+IrcServer.PROPERTY_NUMERIC_005, IrcServer.NUMERIC_005_BOUNCE);
		IrcServer s = start(new IrcNode(nodeSettings()), settings);
		TestClient a = register(s, "alice");
		a.send("VERSION");
		a.send("PING sync");
		List<IrcMessage> got = a.readUntil(m -> m.is("PONG"));
		assertEquals(1, only(got, "351").size());
		assertTrue(only(got, "005").isEmpty(), got.toString());
	}

	@Test
	void admin() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		a.send("ADMIN");
		IrcMessage none = a.readCommand("423");
		assertEquals("irc.example.net", none.getParam(1));
		a.send("ADMIN other.example.org");
		a.readCommand("402");

		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_ADMIN_LOCATION_1, "Somewhere, USA");
		p.setProperty(IrcNode.PROPERTY_ADMIN_EMAIL, "irc@example.net");
		IrcServer s2 = start(p);
		TestClient b = register(s2, "bob");
		b.send("ADMIN");
		List<IrcMessage> got = upTo(b, "259");
		assertEquals(4, got.size(), got.toString());
		assertEquals("256", got.get(0).getCommand());
		assertEquals("Somewhere, USA", got.get(1).getLastParam());
		assertEquals("", got.get(2).getLastParam());
		assertEquals("irc@example.net", got.get(3).getLastParam());
	}

	@Test
	void wallopsGoesToOperatorsOnlyAndToUsersWithModeW() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient op = register(s, "op");
		TestClient a = register(s, "alice");
		TestClient b = register(s, "bob");
		a.send("MODE alice +w");
		a.readCommand("MODE");
		s.getNode().findUser("op").setMode('o');

		a.send("WALLOPS :not allowed");
		a.readCommand("481");
		op.send("WALLOPS");
		op.readCommand("461");
		op.send("WALLOPS :maintenance at noon");
		IrcMessage w = a.readCommand("WALLOPS");
		assertEquals("op", w.getPrefix().getNickname());
		assertEquals("maintenance at noon", w.getParam(0));
		// bob has no mode w
		b.send("PING sync");
		List<IrcMessage> got = b.readUntil(m -> m.is("PONG"));
		assertTrue(got.stream().noneMatch(m -> m.is("WALLOPS")), got.toString());
		assertNotNull(w);
	}

	@Test
	void queryCommandsNeedRegistration() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		for (String cmd : new String[] {"AWAY :x", "ISON a", "USERHOST a", "WHO", "WHOIS a", "WHOWAS a", "VERSION", "TIME",
				"ADMIN", "INFO", "STATS u", "WALLOPS :x"}) {
			c.send(cmd);
			IrcMessage m = c.read();
			assertEquals("451", m.getCommand(), cmd+" -> "+m.toLine());
		}
	}
}
