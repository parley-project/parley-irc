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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedReader;
import java.io.PipedWriter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.client.Pirc;

/** The terminal client, with its input and output in pipes, against the real server */
class PircTest extends ServerTestBase {

	private PipedWriter typed;
	private Thread runner;
	private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
	private final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
	private final AtomicInteger exit = new AtomicInteger(-1);

	@AfterEach
	void end() throws Exception {
		if( typed != null ) {
			typed.close();
		}
		if( runner != null ) {
			runner.join(10000);
		}
		out.close();
	}

	private synchronized String output() {
		return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
	}

	private void start(String... args) throws IOException {
		typed = new PipedWriter();
		PipedReader in = new PipedReader(typed);
		Pirc pirc = new Pirc(in, out);
		runner = new Thread(() -> {
			try {
				exit.set(pirc.run(args));
			} catch (IOException e) {
				exit.set(99);
			}
		}, "pirc-test");
		runner.start();
	}

	private void type(String line) throws IOException {
		typed.write(line+"\n");
		typed.flush();
	}

	private void waitFor(String text) throws InterruptedException {
		for (int i = 0; i < 100; i++) {
			if( output().contains(text) ) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("no '"+text+"' in "+output());
	}

	@Test
	void chatsWithAnotherUser() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		TestClient bob = register(s, "bob");
		start("-p", Integer.toString(s.getLocalPort()), "-n", "alice", "-j", "#talk", "127.0.0.1");
		waitFor("* connected as alice");
		waitFor("alice joined #talk");
		bob.send("JOIN #talk");
		bob.readCommand("366");
		waitFor("bob joined #talk");
		// text goes to the current channel, the last one joined
		type("hello everyone");
		assertEquals("hello everyone", bob.readCommand("PRIVMSG").getLastParam());
		bob.send("PRIVMSG #talk :hi alice");
		waitFor("[#talk] <bob> hi alice");
		bob.send("PRIVMSG #talk :\u0001ACTION waves\u0001");
		waitFor("[#talk] * bob waves");
		type("/me nods");
		assertEquals("\u0001ACTION nods\u0001", bob.readCommand("PRIVMSG").getLastParam());
		type("/msg bob private words");
		assertEquals("private words", bob.readCommand("PRIVMSG").getLastParam());
		type("/query bob");
		type("again");
		assertEquals("again", bob.readCommand("PRIVMSG").getLastParam());
		// /query set the target to bob: back to the channel
		type("/query #talk");
		type("/topic the topic");
		waitFor("alice set the topic of #talk: the topic");
		type("/nick alicia");
		waitFor("alice is now alicia");
		type("/names");
		waitFor("353");
		type("/whois bob");
		waitFor("311");
		type("/mode #talk +m");
		waitFor("sets mode +m on #talk");
		type("/raw TIME");
		waitFor("391");
		type("/bogus");
		waitFor("421");
		type("/part #talk bye");
		waitFor("alicia left #talk (bye)");
		type("/help");
		waitFor("/join #chan");
		type("/quit so long");
		runner.join(10000);
		assertEquals(0, exit.get());
		assertTrue(output().contains("disconnected"), output());
	}

	@Test
	void takesOverTheNicknameWhenItIsFree() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		start("-p", Integer.toString(s.getLocalPort()), "-n", "tony", "-u", "tb", "-r", "Tony B", "127.0.0.1");
		waitFor("* connected as tony");
		IrcUser u = s.getNode().findUser("tony");
		assertEquals("tb", u.getUser());
		assertEquals("Tony B", u.getRealName());
		// end of input: it quits
		typed.close();
		typed = null;
		runner.join(10000);
		assertEquals(0, exit.get());
	}

	@Test
	void badArgumentsAndNoServer() throws Exception {
		start("-x", "host");
		runner.join(10000);
		assertEquals(1, exit.get());
		assertTrue(output().contains("usage: pirc"), output());
		typed.close();
		typed = null;
		runner = null;

		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		int port = s.getLocalPort();
		s.stop();
		start("-p", Integer.toString(port), "-n", "tony", "127.0.0.1");
		runner.join(40000);
		assertEquals(2, exit.get());
		assertTrue(output().contains("can't connect"), output());
	}

	@Test
	void commandsNeedWhatTheyNeed() throws Exception {
		IrcServer s = start(new IrcNode(nodeSettings()), new Properties());
		start("-p", Integer.toString(s.getLocalPort()), "-n", "tony", "127.0.0.1");
		waitFor("* connected as tony");
		type("hello");
		waitFor("no current target");
		type("/join");
		waitFor("usage: /join");
		type("/msg bob");
		waitFor("usage: /msg");
		type("/part");
		waitFor("usage: /part");
	}
}
