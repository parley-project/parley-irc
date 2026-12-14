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
 * Stage 2 step (a): the exception (e) and invitation (I) lists of RFC 2811 sections 4.3.1 and 4.3.2.
 */
class Stage2ListsTest extends ServerTestBase {

	private static List<IrcMessage> join(TestClient c, String channel) throws IOException {
		c.send("JOIN "+channel);
		return c.readUntil(m -> m.is("366") || m.is("471") || m.is("473") || m.is("474") || m.is("475"));
	}

	private static boolean has(List<IrcMessage> got, String command) {
		return got.stream().anyMatch(m -> m.is(command));
	}

	@Test
	void anExceptionLetsAUserPastABan() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		join(alice, "#p");
		alice.send("MODE #p +b *!*@*");
		assertEquals(List.of("#p", "+b", "*!*@*"), alice.readCommand("MODE").getParams());
		assertTrue(has(join(bob, "#p"), "474"));
		alice.send("MODE #p +e bob");
		assertEquals(List.of("#p", "+e", "bob!*@*"), alice.readCommand("MODE").getParams());
		assertFalse(has(join(bob, "#p"), "474"));
		// on the channel, bob speaks although the ban matches him
		alice.readCommand("JOIN");
		bob.send("PRIVMSG #p :hi");
		assertEquals("hi", alice.readCommand("PRIVMSG").getLastParam());
		// without the exception he is banned again
		alice.send("MODE #p -e BOB!*@*");
		assertEquals(List.of("#p", "-e", "bob!*@*"), alice.readCommand("MODE").getParams());
		bob.send("PRIVMSG #p :again");
		bob.readCommand("404");
	}

	@Test
	void anInvitationMaskLetsAUserIntoAnInviteOnlyChannel() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		join(alice, "#p");
		alice.send("MODE #p +i");
		alice.readCommand("MODE");
		assertTrue(has(join(bob, "#p"), "473"));
		alice.send("MODE #p +I bob");
		assertEquals(List.of("#p", "+I", "bob!*@*"), alice.readCommand("MODE").getParams());
		assertFalse(has(join(bob, "#p"), "473"));
		// the exception list does not let anyone past +i, and the invitation list not past a ban
		bob.send("PART #p");
		bob.readCommand("PART");
		alice.send("MODE #p -I bob");
		alice.readCommand("MODE");
		alice.send("MODE #p +e bob");
		alice.readCommand("MODE");
		assertTrue(has(join(bob, "#p"), "473"));
		alice.send("MODE #p -e+Ib bob bob bob");
		alice.readCommand("MODE");
		assertTrue(has(join(bob, "#p"), "474"));
	}

	@Test
	void theListsAreShownToAnyoneOnTheChannel() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		TestClient bob = register(s, "bob");
		join(alice, "#p");
		join(bob, "#p");
		alice.send("MODE #p +eI carol dave");
		assertEquals(List.of("#p", "+eI", "carol!*@*", "dave!*@*"), alice.readCommand("MODE").getParams());
		bob.send("MODE #p e");
		IrcMessage e = bob.readCommand("348");
		assertEquals(List.of("bob", "#p", "carol!*@*"), e.getParams());
		assertEquals("End of channel exception list", bob.readCommand("349").getLastParam());
		bob.send("MODE #p I");
		assertEquals("dave!*@*", bob.readCommand("346").getParam(2));
		assertEquals("End of channel invite list", bob.readCommand("347").getLastParam());
		// a list asked for twice in one MODE is shown once
		bob.send("MODE #p ee");
		bob.readCommand("348");
		bob.readCommand("349");
		bob.send("PING sync");
		bob.readCommand("PONG");
		// an ordinary member can't change them
		bob.send("MODE #p +e bob");
		bob.readCommand("482");
	}

	@Test
	void theListsAreInTheServersSupportedModes() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = new TestClient(s.getLocalPort());
		alice.send("NICK alice");
		alice.send("USER alice 0 * :alice");
		List<IrcMessage> got = alice.readUntil(m -> m.is("005") && m.toString().contains("CHANMODES"));
		IrcMessage five = got.get(got.size()-1);
		assertTrue(five.toString().contains("CHANMODES=beI,k,l,aimnpqrst"), five.toString());
		alice.close();
	}

	/** A full list answers 478 for the mask that doesn't fit, and a mask already there is not an error */
	@Test
	void aFullListSays478() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient alice = register(s, "alice");
		join(alice, "#p");
		for (char mode : new char[] { 'b', 'e', 'I' }) {
			for (int i = 0; i < IrcChannel.MAX_BANS; i++) {
				alice.send("MODE #p +"+mode+" n"+i);
				alice.readCommand("MODE");
			}
			alice.send("MODE #p +"+mode+" one.too.many");
			IrcMessage full = alice.readCommand("478");
			assertEquals(List.of("alice", "#p", String.valueOf(mode), "Channel list is full"), full.getParams());
			// one already on the list is not "full" and not a change
			alice.send("MODE #p +"+mode+" n0");
			alice.send("PING sync");
			List<IrcMessage> got = alice.readUntil(m -> m.is("PONG"));
			assertFalse(has(got, "478"));
			assertFalse(has(got, "MODE"));
		}
	}
}
