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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * Stage 2 step (b): '+' channels (RFC 2811 sections 2.3 and 2.4.1): no channel modes except t, no operators.
 */
class Stage2PlusChannelsTest extends ServerTestBase {

	private static List<IrcMessage> join(TestClient c, String channel) throws IOException {
		c.send("JOIN "+channel);
		return c.readUntil(m -> m.is("366") || m.is("403") || m.is("474"));
	}

	private static boolean has(List<IrcMessage> got, String command) {
		return got.stream().anyMatch(m -> m.is(command));
	}

	@Test
	void aPlusChannelHasNoOperatorsAndOnlyTheTFlag() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		List<IrcMessage> got = join(alice, "+open");
		assertFalse(has(got, "403"));
		// nobody is "@": the first member is not an operator
		IrcMessage names = got.stream().filter(m -> m.is("353")).findFirst().get();
		assertEquals("alice", names.getLastParam());
		join(bob, "+open");
		assertFalse(s.getNode().findChannel("+open").isOperator(s.getNode().findUser("alice")));
		assertTrue(s.getNode().findChannel("+open").isModeless());
		assertFalse(s.getNode().findChannel("#open") != null);
		// its modes: +t
		bob.send("MODE +open");
		assertEquals(List.of("bob", "+open", "+t"), bob.readCommand("324").getParams());
	}

	@Test
	void aPlusChannelRefusesEveryModeChange() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		join(alice, "+open");
		for (String change : new String[] { "+i", "-t", "+o alice", "+b bob", "+k key", "b", "e", "I", "+l 3" }) {
			alice.send("MODE +open "+change);
			IrcMessage no = alice.readCommand("477");
			assertEquals(List.of("alice", "+open", "Channel doesn't support modes"), no.getParams(), change);
		}
		alice.send("MODE +open");
		assertEquals(List.of("alice", "+open", "+t"), alice.readCommand("324").getParams());
	}

	/** t is set and there are no operators, so a member sets the topic (decision D64); a stranger doesn't */
	@Test
	void anyMemberSetsTheTopicOfAPlusChannel() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		TestClient carol = register(s, "carol");
		join(alice, "+open");
		join(bob, "+open");
		alice.readCommand("JOIN");
		bob.send("TOPIC +open :set by a member");
		assertEquals(List.of("+open", "set by a member"), alice.readCommand("TOPIC").getParams());
		carol.send("TOPIC +open :from outside");
		carol.readCommand("442");
		// a # channel still holds the topic back with +t
		join(alice, "#c");
		join(bob, "#c");
		alice.send("MODE #c +t");
		alice.readCommand("MODE");
		bob.send("TOPIC #c :no");
		bob.readCommand("482");
	}

	@Test
	void noOneCanKickOnAPlusChannelAndItIsInTheSupportedChannelTypes() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = new TestClient(s.getLocalPort());
		alice.send("NICK alice");
		alice.send("USER alice 0 * :alice");
		List<IrcMessage> got = alice.readUntil(m -> m.is("005") && m.toString().contains("CHANTYPES"));
		assertTrue(got.get(got.size()-1).toString().contains("CHANTYPES=#&+"), got.get(got.size()-1).toString());
		alice.readUntil(m -> m.is("376") || m.is("422"));
		TestClient bob = register(s, "bob");
		join(alice, "+open");
		join(bob, "+open");
		alice.send("KICK +open bob");
		alice.readCommand("482");
		alice.close();
	}
}
