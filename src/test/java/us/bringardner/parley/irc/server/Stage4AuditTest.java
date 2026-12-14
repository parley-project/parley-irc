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
 */
package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 4, the RFC 1459 audit: the optional commands SUMMON, USERS (disabled, RFC 2812 sections 4.5 and 4.6) and
 * TRACE (section 3.4.8), which RFC 1459 section 4.3.6 describes (decision D97).
 */
class Stage4AuditTest extends ServerTestBase {

	private List<IrcMessage> ask(TestClient c, String line) throws IOException {
		c.send(line);
		c.send("PING sync");
		return c.readUntil(m -> m.is("PONG"));
	}

	private static boolean has(List<IrcMessage> l, String cmd) {
		return l.stream().anyMatch(m -> m.is(cmd));
	}

	@Test
	void summonAndUsersAreDisabled() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		assertTrue(has(ask(a, "SUMMON bob"), "445"));
		assertTrue(has(ask(a, "USERS"), "446"));
		assertTrue(has(ask(a, "SUMMON"), "411"));
		assertTrue(has(ask(a, "SUMMON bob nowhere.example"), "402"));
		assertTrue(has(ask(a, "USERS nowhere.example"), "402"));
		a.close();
	}

	@Test
	void traceShowsUsersOnlyToAnOperator() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		List<IrcMessage> got = ask(a, "TRACE");
		assertTrue(has(got, "262"));
		assertEquals(0, got.stream().filter(m -> m.is("205")).count());
		TestClient o = register(s, "oper");
		o.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		o.readCommand("381");
		got = ask(o, "TRACE");
		assertEquals(1, got.stream().filter(m -> m.is("205")).count());
		assertEquals(1, got.stream().filter(m -> m.is("204")).count());
		assertTrue(has(got, "262"));
		o.close();
		a.close();
	}

	@Test
	void traceOfAUserOrAnUnknownServer() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		register(s, "bob").close();
		TestClient b = register(s, "bob2");
		assertTrue(has(ask(a, "TRACE bob2"), "205"));
		assertTrue(has(ask(a, "TRACE nowhere.example"), "402"));
		b.close();
		a.close();
	}

	private TestClient oper(IrcServer s) throws IOException {
		TestClient o = register(s, "oper");
		o.send("OPER "+OPER_NAME+" "+OPER_PASSWORD);
		o.readCommand("381");
		return o;
	}

	@Test
	void rehashDieAndRestartAreForOperatorsOnly() throws Exception {
		IrcServer s = start(nodeSettings());
		CountDownLatch ran = new CountDownLatch(1);
		s.setRehashHook(n -> ran.countDown());
		s.setDieHook(n -> ran.countDown());
		s.setRestartHook(n -> ran.countDown());
		TestClient a = register(s, "alice");
		assertTrue(has(ask(a, "REHASH"), "481"));
		assertTrue(has(ask(a, "DIE"), "481"));
		assertTrue(has(ask(a, "RESTART"), "481"));
		assertEquals(1, ran.getCount());
		a.close();
	}

	@Test
	void rehashAnswers382AndCallsTheHook() throws Exception {
		IrcServer s = start(nodeSettings());
		AtomicReference<String> who = new AtomicReference<String>();
		CountDownLatch ran = new CountDownLatch(1);
		s.setRehashHook(n -> {
			who.set(n);
			ran.countDown();
		});
		TestClient o = oper(s);
		assertTrue(has(ask(o, "REHASH"), "382"));
		assertTrue(ran.await(5, TimeUnit.SECONDS));
		assertEquals("oper", who.get());
		o.close();
	}

	@Test
	void rehashWithNoHookStillAnswers() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient o = oper(s);
		assertTrue(has(ask(o, "REHASH"), "382"));
		o.close();
	}

	@Test
	void dieAndRestartCallTheirHooksAndWithNoneAreUnknown() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient o = oper(s);
		assertTrue(has(ask(o, "DIE"), "421"));
		assertTrue(has(ask(o, "RESTART"), "421"));
		AtomicReference<String> which = new AtomicReference<String>("");
		CountDownLatch ran = new CountDownLatch(2);
		s.setDieHook(n -> {
			which.updateAndGet(x -> x+"die:"+n+";");
			ran.countDown();
		});
		s.setRestartHook(n -> {
			which.updateAndGet(x -> x+"restart:"+n+";");
			ran.countDown();
		});
		ask(o, "DIE");
		ask(o, "RESTART");
		assertTrue(ran.await(5, TimeUnit.SECONDS));
		assertTrue(which.get().contains("die:oper;"));
		assertTrue(which.get().contains("restart:oper;"));
		o.close();
	}

	@Test
	void aHookThatFailsDoesNotHurtTheServer() throws Exception {
		IrcServer s = start(nodeSettings());
		CountDownLatch ran = new CountDownLatch(1);
		s.setDieHook(n -> {
			ran.countDown();
			throw new IllegalStateException("host said no");
		});
		TestClient o = oper(s);
		ask(o, "DIE");
		assertTrue(ran.await(5, TimeUnit.SECONDS));
		assertTrue(has(ask(o, "TRACE"), "262"));
		o.close();
	}

	@Test
	void aChannelModeThatNeedsAParameterAnswers461WithoutIt() throws Exception {
		IrcServer s = start(nodeSettings());
		TestClient a = register(s, "alice");
		a.send("JOIN #c");
		a.readCommand("366");
		for (String m : new String[] { "+k", "+l", "+o", "+v", "-o", "-v" }) {
			List<IrcMessage> got = ask(a, "MODE #c "+m);
			assertTrue(has(got, "461"), m);
			assertEquals(false, has(got, "MODE"), m);
		}
		// with the parameter, and the ones that need none, nothing changes
		assertEquals(false, has(ask(a, "MODE #c +k key"), "461"));
		assertEquals(false, has(ask(a, "MODE #c -k"), "461"));
		assertEquals(false, has(ask(a, "MODE #c -l"), "461"));
		assertEquals(false, has(ask(a, "MODE #c +b"), "461"));
		a.close();
	}
}
