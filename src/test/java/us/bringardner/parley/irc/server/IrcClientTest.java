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
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.client.IrcClient;
import us.bringardner.parley.irc.client.IrcListener;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Prefix;

/** The client library of stage 1 step (d), against the real server */
class IrcClientTest extends ServerTestBase {

	private final List<IrcClient> made = new ArrayList<IrcClient>();

	@AfterEach
	void closeClients() {
		for (IrcClient c : made) {
			c.close();
		}
		made.clear();
	}

	/** The events of a client, as text, in the order they came */
	private static final class Events implements IrcListener {
		final BlockingQueue<String> queue = new LinkedBlockingQueue<String>();

		@Override
		public void onRegistered(String nick, IrcMessage welcome) {
			queue.add("registered "+nick);
		}

		@Override
		public void onPrivmsg(Prefix from, String target, String text) {
			queue.add("privmsg "+from.getNickname()+" "+target+" "+text);
		}

		@Override
		public void onNotice(Prefix from, String target, String text) {
			queue.add("notice "+(from.isServer() ? from.getServerName() : from.getNickname())+" "+target+" "+text);
		}

		@Override
		public void onJoin(Prefix who, String channel) {
			queue.add("join "+who.getNickname()+" "+channel);
		}

		@Override
		public void onPart(Prefix who, String channel, String reason) {
			queue.add("part "+who.getNickname()+" "+channel+" "+reason);
		}

		@Override
		public void onQuit(Prefix who, String reason) {
			queue.add("quit "+who.getNickname()+" "+reason);
		}

		@Override
		public void onKick(Prefix by, String channel, String nick, String reason) {
			queue.add("kick "+by.getNickname()+" "+channel+" "+nick+" "+reason);
		}

		@Override
		public void onNick(Prefix who, String newNick) {
			queue.add("nick "+who.getNickname()+" "+newNick);
		}

		@Override
		public void onTopic(Prefix who, String channel, String topic) {
			queue.add("topic "+who.getNickname()+" "+channel+" "+topic);
		}

		@Override
		public void onMode(Prefix who, String target, List<String> modes) {
			queue.add("mode "+who.getNickname()+" "+target+" "+String.join(" ", modes));
		}

		@Override
		public void onInvite(Prefix who, String nick, String channel) {
			queue.add("invite "+who.getNickname()+" "+nick+" "+channel);
		}

		@Override
		public void onNumeric(IrcMessage msg) {
			queue.add("numeric "+msg.getCommand());
		}

		@Override
		public void onDisconnected(String reason) {
			queue.add("disconnected "+reason);
		}

		/** Wait for the event, skipping the ones before it; fails if it doesn't come */
		void expect(String event) throws InterruptedException {
			List<String> skipped = new ArrayList<String>();
			while( true ) {
				String got = queue.poll(5, TimeUnit.SECONDS);
				if( got == null ) {
					fail("no event '"+event+"'; saw "+skipped);
				}
				if( got.equals(event) ) {
					return;
				}
				skipped.add(got);
			}
		}

		void expectStart(String start) throws InterruptedException {
			while( true ) {
				String got = queue.poll(5, TimeUnit.SECONDS);
				if( got == null ) {
					fail("no event starting '"+start+"'");
				}
				if( got.startsWith(start) ) {
					return;
				}
			}
		}
	}

	private IrcClient client(IrcServer s, String nick, Events events) {
		IrcClient c = new IrcClient();
		made.add(c);
		c.setHost("127.0.0.1");
		c.setPort(s.getLocalPort());
		c.setNick(nick);
		c.setRegistrationTimeout(5000);
		if( events != null ) {
			c.addListener(events);
		}
		return c;
	}

	private IrcClient connected(IrcServer s, String nick, Events events) throws IOException {
		IrcClient c = client(s, nick, events);
		c.connect();
		return c;
	}

	@Test
	void connectRegistersTheClient() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events e = new Events();
		IrcClient c = connected(s, "tony", e);
		assertTrue(c.isConnected());
		assertEquals("tony", c.getNick());
		e.expect("registered tony");
		assertTrue(s.getNode().findUser("tony") != null);
		assertThrows(IOException.class, () -> c.connect());
	}

	@Test
	void aNicknameInUseGetsAnAlternateThenUnderscores() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		register(s, "tony");
		IrcClient a = client(s, "tony", null);
		a.setAlternateNicks("tony2");
		a.connect();
		assertEquals("tony2", a.getNick());
		IrcClient b = connected(s, "tony", null);
		assertEquals("tony_", b.getNick());
		assertTrue(s.getNode().findUser("tony_") != null);
	}

	@Test
	void aNicknameInUseWithNothingToTryFails() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		register(s, "tony");
		register(s, "tony_");
		register(s, "tony__");
		register(s, "tony___");
		IrcClient c = client(s, "tony", null);
		IOException e = assertThrows(IOException.class, () -> c.connect());
		assertTrue(e.getMessage().contains("in use"), e.getMessage());
		assertFalse(c.isConnected());
	}

	@Test
	void anErroneousNicknameFails() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		IrcClient c = client(s, "1bad", null);
		IOException e = assertThrows(IOException.class, () -> c.connect());
		assertTrue(e.getMessage().contains("erroneous"), e.getMessage());
	}

	@Test
	void aWrongConnectionPasswordFails() throws Exception {
		Properties settings = new Properties();
		java.io.File secret = java.io.File.createTempFile("irc", ".pw");
		try {
			java.nio.file.Files.write(secret.toPath(), "s3cret\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			java.nio.file.Files.setPosixFilePermissions(secret.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
			settings.setProperty("parley.irc.password", "@file:"+secret.getAbsolutePath());
			settings.setProperty("parley.irc.loginFailureDelay", "100ms");
			IrcServer s = start(new IrcNode(nodeSettings()), settings);
			IrcClient bad = client(s, "tony", null);
			bad.setPassword("nope");
			assertThrows(IOException.class, () -> bad.connect());
			IrcClient good = client(s, "tony", null);
			good.setPassword("s3cret");
			good.connect();
			assertTrue(good.isConnected());
		} finally {
			secret.delete();
		}
	}

	@Test
	void connectFailsWhereNothingListens() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		int port = s.getLocalPort();
		s.stop();
		IrcClient c = client(s, "tony", null);
		c.setPort(port);
		assertThrows(IOException.class, () -> c.connect());
	}

	@Test
	void commandsFailWhenNotConnected() {
		IrcClient c = new IrcClient();
		made.add(c);
		assertThrows(IOException.class, () -> c.join("#x"));
		assertThrows(IOException.class, () -> c.privmsg("bob", "hi"));
		assertThrows(IOException.class, () -> c.connect());
	}

	@Test
	void messagesGoBetweenClients() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events ae = new Events();
		Events be = new Events();
		IrcClient a = connected(s, "alice", ae);
		IrcClient b = connected(s, "bob", be);
		a.privmsg("bob", "hello bob");
		be.expect("privmsg alice bob hello bob");
		a.notice("bob", "a notice");
		be.expect("notice alice bob a notice");
		a.action("bob", "waves");
		be.expect("privmsg alice bob \u0001ACTION waves\u0001");
		// line breaks make several messages
		a.privmsg("bob", "one\ntwo\r\nthree");
		be.expect("privmsg alice bob one");
		be.expect("privmsg alice bob two");
		be.expect("privmsg alice bob three");
		a.join("#talk");
		ae.expect("join alice #talk");
		b.join("#talk");
		ae.expect("join bob #talk");
		a.privmsg("#talk", "to all");
		be.expect("privmsg alice #talk to all");
		// an error from the server (no such nick) is a numeric
		a.privmsg("nobody", "x");
		ae.expect("numeric 401");
	}

	@Test
	void aLongLineIsCutIntoMessages() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events be = new Events();
		IrcClient a = connected(s, "alice", null);
		connected(s, "bob", be);
		StringBuilder text = new StringBuilder();
		for (int i = 0; i < 1000; i++) {
			text.append((char)('a'+i%26));
		}
		a.privmsg("bob", text.toString());
		StringBuilder got = new StringBuilder();
		while( got.length() < text.length() ) {
			String ev = be.queue.poll(5, TimeUnit.SECONDS);
			assertTrue(ev != null, "only "+got.length()+" characters came");
			if( ev.startsWith("privmsg alice bob ") ) {
				got.append(ev.substring("privmsg alice bob ".length()));
			}
		}
		assertEquals(text.toString(), got.toString());
	}

	@Test
	void theClientFollowsItsChannels() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events ae = new Events();
		Events be = new Events();
		IrcClient a = connected(s, "alice", ae);
		IrcClient b = connected(s, "bob", be);
		a.join("#talk");
		ae.expect("join alice #talk");
		assertTrue(a.isOn("#TALK"));
		assertEquals(Arrays.asList("#talk"), a.getChannelNames());
		a.topic("#talk", "the topic");
		ae.expect("topic alice #talk the topic");
		assertEquals("the topic", a.getTopic("#talk"));
		b.join("#talk");
		be.expect("join bob #talk");
		ae.expect("join bob #talk");
		// NAMES came with the join: alice is the operator
		be.expectStart("numeric 366");
		assertEquals("@", b.getMemberPrefixes("#talk", "alice"));
		assertEquals("", b.getMemberPrefixes("#talk", "bob"));
		assertTrue(b.getMembers("#talk").containsAll(Arrays.asList("alice", "bob")));
		assertEquals("the topic", b.getTopic("#talk"));
		// MODE +o and +v change the prefixes
		a.mode("#talk", "+o", "bob");
		be.expect("mode alice #talk +o bob");
		assertEquals("@", b.getMemberPrefixes("#talk", "bob"));
		a.mode("#talk", "-o+v", "bob", "bob");
		be.expect("mode alice #talk -o+v bob bob");
		assertEquals("+", b.getMemberPrefixes("#talk", "bob"));
		// a nick change
		b.nick("robert");
		be.expect("nick bob robert");
		assertEquals("robert", b.getNick());
		ae.expect("nick bob robert");
		assertTrue(a.getMembers("#talk").contains("robert"));
		assertFalse(a.getMembers("#talk").contains("bob"));
		// a part, a kick, a quit
		b.part("#talk", "bye");
		ae.expect("part robert #talk bye");
		assertFalse(a.getMembers("#talk").contains("robert"));
		// the client's own PART comes back to it on its own thread
		be.expect("part robert #talk bye");
		assertFalse(b.isOn("#talk"));
		Events ce = new Events();
		IrcClient c = connected(s, "carol", ce);
		c.join("#talk");
		ae.expect("join carol #talk");
		a.kick("#talk", "carol", "out");
		ae.expect("kick alice #talk carol out");
		assertFalse(a.getMembers("#talk").contains("carol"));
		ce.expect("kick alice #talk carol out");
		assertFalse(c.isOn("#talk"));
		IrcClient d = connected(s, "dave", null);
		d.join("#talk");
		ae.expect("join dave #talk");
		d.quit("gone");
		ae.expect("quit dave Quit: gone");
		assertFalse(a.getMembers("#talk").contains("dave"));
	}

	@Test
	void inviteAndWhois() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events be = new Events();
		IrcClient a = connected(s, "alice", null);
		connected(s, "bob", be);
		a.join("#private");
		a.invite("bob", "#private");
		be.expect("invite alice bob #private");
		a.whois("bob");
		// 311 and 318 reach the listener as numerics
		Events ae = new Events();
		a.addListener(ae);
		a.whois("bob");
		ae.expect("numeric 311");
		ae.expect("numeric 318");
		a.away("lunch");
		a.away(null);
		a.names("#private");
		ae.expect("numeric 353");
		a.list();
		ae.expect("numeric 323");
		a.who("bob");
		ae.expect("numeric 315");
	}

	@Test
	void theClientAnswersPing() throws Exception {
		Properties node = nodeSettings();
		node.setProperty(IrcNode.PROPERTY_PING_INTERVAL, "1s");
		node.setProperty(IrcNode.PROPERTY_PING_TIMEOUT, "2s");
		IrcServer s = start(new IrcNode(node), new Properties());
		IrcClient c = connected(s, "tony", new Events());
		// quiet for longer than the interval plus the timeout: the server drops a client that doesn't PONG
		Thread.sleep(4500);
		assertTrue(c.isConnected());
		assertTrue(s.getNode().findUser("tony") != null);
	}

	@Test
	void quitAndServerCloseAreTold() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		Events e = new Events();
		IrcClient c = connected(s, "tony", e);
		c.quit("so long");
		e.expectStart("disconnected");
		assertFalse(c.isConnected());
		// the user is gone from the server
		for (int i = 0; i < 50 && s.getNode().findUser("tony") != null; i++) {
			Thread.sleep(100);
		}
		assertTrue(s.getNode().findUser("tony") == null);
		// reconnecting works
		c.connect();
		assertTrue(c.isConnected());
		// killed by an operator: the ERROR text is the reason
		IrcClient op = connected(s, "boss", null);
		op.oper(OPER_NAME, OPER_PASSWORD);
		Events e2 = new Events();
		c.addListener(e2);
		for (int i = 0; i < 50 && !s.getNode().findUser("boss").isOperator(); i++) {
			Thread.sleep(100);
		}
		op.send(IrcMessage.of("KILL", "tony", "bad"));
		e2.expectStart("disconnected Closing Link");
	}
}
