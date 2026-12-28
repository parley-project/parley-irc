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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Tag;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.irc.protocol.IrcMessage;

/** Registration (RFC 2812 section 3.1) and the welcome replies */
@Tag("smoke")
class RegistrationTest extends ServerTestBase {

	@Test
	void registersAndWelcomes() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		c.send("NICK tony");
		c.send("USER tb 8 * :Tony B");
		List<IrcMessage> got = c.readUntil(m -> m.is("MODE"));

		assertEquals("001", got.get(0).getCommand());
		assertEquals("irc.example.net", got.get(0).getPrefix().getServerName());
		assertEquals("tony", got.get(0).getParam(0));
		assertEquals("Welcome to the Internet Relay Network tony!tb@127.0.0.1", got.get(0).getLastParam());
		assertEquals("002", got.get(1).getCommand());
		assertEquals("003", got.get(2).getCommand());
		IrcMessage myInfo = got.get(3);
		assertEquals("004", myInfo.getCommand());
		assertEquals("irc.example.net", myInfo.getParam(1));
		assertEquals(IrcNode.USER_MODES, myInfo.getParam(3));
		IrcMessage isupport = got.get(4);
		assertEquals("005", isupport.getCommand());
		assertTrue(isupport.getParams().contains("CASEMAPPING=rfc1459"), isupport.toLine());
		assertTrue(isupport.getParams().contains("NICKLEN=9"), isupport.toLine());
		assertEquals("are supported by this server", isupport.getLastParam());
		assertTrue(got.stream().anyMatch(m -> m.is("251") && m.getLastParam().startsWith("There are 1 users")));
		assertTrue(got.stream().anyMatch(m -> m.is("255")));
		// no MOTD file: an empty message of the day, never an error (T230)
		assertTrue(got.stream().anyMatch(m -> m.is("375")));
		assertTrue(got.stream().anyMatch(m -> m.is("376")));
		assertFalse(got.stream().anyMatch(m -> m.is("422")), "a client is never sent an error for no message of the day");
		// mode bit 3 (8) is +i
		IrcMessage mode = got.get(got.size()-1);
		assertEquals("tony", mode.getParam(0));
		assertEquals("+i", mode.getParam(1));
	}

	@Test
	void acceptsRfc1459User() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		// USER user host server :real name, the order of NICK and USER doesn't matter
		c.send("USER tb tony-pc irc.example.net :Tony B");
		c.send("NICK tony");
		IrcMessage welcome = c.readCommand("001");
		assertEquals("tony", welcome.getParam(0));
		c.readCommand("376");
		c.send("MODE tony");
		IrcMessage modes = c.readCommand("221");
		assertEquals("+", modes.getParam(1));
	}

	@Test
	void bareLfAndCrEndMessages() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		c.sendRaw("NICK tony\nUSER tb 0 * :Tony B\r");
		assertEquals("tony", c.readCommand("001").getParam(0));
	}

	@Test
	void nickErrors() throws IOException {
		IrcServer s = start(nodeSettings());
		register(s, "tony");
		TestClient c = connect(s);
		c.send("NICK");
		assertEquals("*", c.readCommand("431").getParam(0));
		c.send("NICK 9lives");
		assertEquals("9lives", c.readCommand("432").getParam(1));
		c.send("NICK abcdefghij");
		c.readCommand("432");
		// RFC 1459 case mapping: {} are the lower case of []
		c.send("NICK TONY");
		assertEquals("TONY", c.readCommand("433").getParam(1));
	}

	@Test
	void nickLengthIsASetting() throws IOException {
		Properties p = nodeSettings();
		p.setProperty(IrcNode.PROPERTY_NICK_LENGTH, "16");
		IrcServer s = start(p);
		TestClient c = register(s, "averylongnick16c");
		c.send("LUSERS");
		c.readCommand("255");
	}

	@Test
	void caseMappedNicksCollide() throws IOException {
		IrcServer s = start(nodeSettings());
		register(s, "a[b]");
		TestClient c = connect(s);
		c.send("NICK A{B}");
		c.readCommand("433");
	}

	@Test
	void commandsBeforeRegistration() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		c.send("MOTD");
		assertEquals("*", c.readCommand("451").getParam(0));
		c.send("JOIN #parley");
		assertEquals("*", c.readCommand("451").getParam(0));
		// decision D8
		c.send("CAP LS 302");
		assertEquals("CAP", c.readCommand("421").getParam(1));
		c.send("PING abc");
		IrcMessage pong = c.readCommand("PONG");
		assertEquals("abc", pong.getParam(1));
	}

	@Test
	void unknownCommandAfterRegistration() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = register(s, "tony");
		c.send("FROB x");
		IrcMessage m = c.readCommand("421");
		assertEquals("tony", m.getParam(0));
		assertEquals("FROB", m.getParam(1));
		c.send("CAP END");
		c.readCommand("421");
	}

	@Test
	void userTwiceAndPassAfterRegistration() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = register(s, "tony");
		c.send("USER again 0 * :x");
		c.readCommand("462");
		c.send("PASS secret");
		c.readCommand("462");
		c.send("USER only");
		c.readCommand("462");
	}

	@Test
	void userNeedsFourParameters() throws IOException {
		IrcServer s = start(nodeSettings());
		TestClient c = connect(s);
		c.send("USER tb 0 *");
		assertEquals("USER", c.readCommand("461").getParam(1));
	}

	@Test
	void passwordRequired(@TempDir Path dir) throws IOException {
		// D36: the setting names where the password is kept; @file: needs a file only its owner can read
		FileSource secret = folder(dir).getChild("irc.secret");
		write(secret, "s3cret\n");
		secret.setReadable(false, false);
		secret.setWritable(false, false);
		secret.setReadable(true, true);
		secret.setWritable(true, true);
		Properties serverSettings = new Properties();
		serverSettings.setProperty("parley.irc.password", "@file:"+secret.getAbsolutePath());
		IrcServer s = start(new IrcNode(nodeSettings()), serverSettings);
		assertTrue(s.isPasswordRequired());

		TestClient bad = connect(s);
		bad.send("PASS wrong");
		bad.send("NICK tony");
		bad.send("USER tb 0 * :Tony");
		bad.readCommand("464");
		IrcMessage error = bad.readCommand("ERROR");
		assertTrue(error.getLastParam().contains("Bad password"), error.toLine());
		assertTrue(bad.closedByServer());

		TestClient none = connect(s);
		none.send("NICK tony");
		none.send("USER tb 0 * :Tony");
		none.readCommand("464");

		TestClient good = connect(s);
		good.send("PASS s3cret");
		good.send("NICK tony");
		good.send("USER tb 0 * :Tony");
		assertEquals("tony", good.readCommand("001").getParam(0));
	}

	@Test
	void wrongPassGoesThroughTheFrameworksLoginFailureHandling(@TempDir Path dir) throws IOException {
		FileSource secret = folder(dir).getChild("irc.secret");
		write(secret, "s3cret\n");
		secret.setReadable(false, false);
		secret.setWritable(false, false);
		secret.setReadable(true, true);
		secret.setWritable(true, true);
		Properties serverSettings = new Properties();
		serverSettings.setProperty("parley.irc.password", "@file:"+secret.getAbsolutePath());
		// the framework's settings: a short hold, and a ban after two failures from one address
		serverSettings.setProperty("parley.irc.loginFailureDelay", "300ms");
		serverSettings.setProperty("parley.irc.loginBanFailures", "2");
		IrcServer s = start(new IrcNode(nodeSettings()), serverSettings);

		long begin = System.currentTimeMillis();
		for (int i = 0; i < 2; i++) {
			TestClient bad = connect(s);
			bad.send("PASS wrong");
			bad.send("NICK tony");
			bad.send("USER tb 0 * :Tony");
			// the reply is held for the failure delay, then 464 and ERROR arrive and the link closes
			bad.readCommand("464");
			bad.readCommand("ERROR");
			assertTrue(bad.closedByServer());
		}
		assertTrue(System.currentTimeMillis()-begin >= 500, "the replies were not delayed");

		// the address is banned now: even the right password isn't let in
		TestClient banned = connect(s);
		List<IrcMessage> got = new java.util.ArrayList<IrcMessage>();
		try {
			banned.send("PASS s3cret");
			banned.send("NICK tony");
			banned.send("USER tb 0 * :Tony");
			got = banned.readUntil(m -> m.is("001"));
		} catch (IOException e) {
			// closed without a welcome: the server may close the banned connection before the
			// client has written all three lines ("Broken pipe"), which is the expected result
		}
		assertFalse(got.stream().anyMatch(m -> m.is("001")), got.toString());
	}

	@Test
	void plainPasswordStopsTheStart() {
		Properties serverSettings = new Properties();
		serverSettings.setProperty("parley.irc.password", "s3cret");
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> start(new IrcNode(nodeSettings()), serverSettings));
		assertTrue(e.getMessage().contains("parley.irc.password"), e.getMessage());
		assertFalse(e.getMessage().contains("s3cret"), e.getMessage());
	}

	@Test
	void passWithoutPasswordIsIgnored() throws IOException {
		IrcServer s = start(nodeSettings());
		assertFalse(s.isPasswordRequired());
		TestClient c = connect(s);
		c.send("PASS anything");
		c.send("NICK tony");
		c.send("USER tb 0 * :Tony");
		c.readCommand("001");
	}

	@Test
	void numeric005Bounce() throws IOException {
		Properties serverSettings = new Properties();
		serverSettings.setProperty("parley.irc.numeric005", "bounce");
		IrcServer s = start(new IrcNode(nodeSettings()), serverSettings);
		assertFalse(s.isIsupport());
		TestClient c = connect(s);
		c.send("NICK tony");
		c.send("USER tb 0 * :Tony");
		List<IrcMessage> got = c.readUntil(m -> m.is("376"));
		assertFalse(got.stream().anyMatch(m -> m.is("005")), got.toString());
	}

	@Test
	void badNumeric005() {
		Properties serverSettings = new Properties();
		serverSettings.setProperty("parley.irc.numeric005", "both");
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> start(new IrcNode(nodeSettings()), serverSettings));
		assertTrue(e.getMessage().contains("numeric005"), e.getMessage());
	}

	@Test
	void nodeIsRequired() throws IOException {
		// no node and no data store to make one from: the server must have a data store (decision T66)
		assertThrows(IOException.class, () -> start(null, new Properties()));
		// a node with no name is irc.localhost (decision T68), but a name that isn't a server name is refused
		assertEquals("irc.localhost", new IrcNode(new Properties()).getName());
		Properties p = new Properties();
		p.setProperty(IrcNode.PROPERTY_NAME, "nodots");
		assertThrows(IOException.class, () -> new IrcNode(p));
	}

	@Test
	void nodeInTheDataStoreMotdAndSharing(@TempDir Path dir) throws IOException {
		String longLine = "0123456789".repeat(9);
		// JUnit gives the folder as a Path; everything in it goes through FileSource
		FileSource folder = folder(dir);
		write(folder.getChild("motd.txt"), "Welcome to Parley\n"+longLine+"\n");
		write(folder.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nmotd=motd.txt\nnetwork=ParleyNet\n");
		// D45: the node's folder is the server's DataStore; servers with the same one share the node
		IrcServer a = startIn(folder, new Properties());
		IrcServer b = startIn(folder, new Properties());
		assertNotNull(a.getNode());
		assertEquals(folder.getChild(IrcNode.SETTINGS_FILE).getAbsolutePath(), a.getNode().getLocation());
		assertTrue(a.getNode().getUnknownSettings().isEmpty());
		assertTrue(a.getNode() == b.getNode());

		TestClient c = connect(a);
		c.send("NICK tony");
		c.send("USER tb 0 * :Tony");
		List<IrcMessage> got = c.readUntil(m -> m.is("376"));
		assertTrue(got.stream().anyMatch(m -> m.is("005") && m.getParams().contains("NETWORK=ParleyNet")));
		assertTrue(got.stream().anyMatch(m -> m.is("375")));
		List<String> lines = new java.util.ArrayList<String>();
		got.stream().filter(m -> m.is("372")).forEach(m -> lines.add(m.getLastParam()));
		assertEquals(List.of("- Welcome to Parley", "- "+longLine.substring(0, 80), "- "+longLine.substring(80)), lines);

		// a nick taken on one server is taken on the other
		TestClient other = connect(b);
		other.send("NICK Tony");
		other.readCommand("433");
	}

	@Test
	void dataStoreSettingNamesTheNodeFolder(@TempDir Path dir) throws IOException {
		FileSource folder = folder(dir);
		write(folder.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\n");
		Properties p = new Properties();
		p.setProperty("parley.irc.dataStore", folder.getAbsolutePath());
		IrcServer s = start(null, p);
		assertEquals(folder.getChild(IrcNode.SETTINGS_FILE).getAbsolutePath(), s.getNode().getLocation());
	}

	@Test
	void noDataStoreAndNoNodeStopsTheStart() {
		IOException e = assertThrows(IOException.class, () -> start(null, new Properties()));
		assertTrue(e.getMessage().contains("dataStore"), e.getMessage());
	}

	@Test
	void motdIsAPathInTheDataStoreOrAFileSourceUrl(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		FileSource store = root.getChild("node");
		assertTrue(store.mkdirs());
		FileSource sub = store.getChild("text");
		assertTrue(sub.mkdirs());
		write(sub.getChild("motd.txt"), "In the store\n");
		// a leading slash is still inside the DataStore
		write(store.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nmotd=/text/motd.txt\n");
		IrcServer s = startIn(store, new Properties());
		assertEquals(List.of("In the store"), s.getNode().getMotd());
	}

	/** Decision (Dec 18 2026, T229): whoever writes the message may change, make or remove the file while the server runs */
	@Test
	void theMotdIsReadAgainWhenItsFileChangesWithoutARestart(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		FileSource store = root.getChild("node");
		assertTrue(store.mkdirs());
		write(store.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nmotd=motd.txt\n");
		IrcServer s = startIn(store, new Properties());
		java.time.Clock clock = new java.time.Clock() {
			private volatile long millis = 1_000_000_000_000L;
			@Override public java.time.ZoneId getZone() { return java.time.ZoneId.of("UTC"); }
			@Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
			@Override public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(millis += 3000); }
			@Override public long millis() { return millis += 3000; }
		};
		s.getNode().setClock(clock);
		// no file yet: none
		assertEquals(null, s.getNode().getMotd());
		// made later
		write(store.getChild("motd.txt"), "First\n");
		assertEquals(List.of("First"), s.getNode().getMotd());
		// changed
		write(store.getChild("motd.txt"), "Second one\nand more\n");
		assertEquals(List.of("Second one", "and more"), s.getNode().getMotd());
		// removed
		assertTrue(store.getChild("motd.txt").delete());
		assertEquals(null, s.getNode().getMotd());
	}

	@Test
	void motdFileSourceUrlIsUsedAsItIs(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		FileSource store = root.getChild("node");
		assertTrue(store.mkdirs());
		FileSource motd = root.getChild("shared-motd.txt");
		write(motd, "Shared message\n");
		String url = "filesource:"+motd.getAbsolutePath().replace('\\', '/')+"?sourcetype="+FileSourceFactory.getDefaultFactory().getTypeId();
		write(store.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nmotd="+url.replace("\\", "\\\\")+"\n");
		IrcServer s = startIn(store, new Properties());
		assertEquals(List.of("Shared message"), s.getNode().getMotd());
	}

	@Test
	void missingNodeFolderOrFile(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		assertThrows(IOException.class, () -> IrcNode.open(root.getChild("none"), null));
		// a folder without node.properties is a node with the defaults (decision T68), and a server can start on it
		assertEquals("irc.localhost", IrcNode.open(root, null).getName());
		IrcServer s = startIn(root, new Properties());
		assertEquals("irc.localhost", s.getNode().getName());
	}

	@Test
	void versionComesFromBuildInfo() throws IOException {
		String v = new IrcNode(nodeSettings()).getVersion();
		assertTrue(v.startsWith("parley-irc-"), v);
		assertFalse(v.contains("null"), v);
	}

	@Test
	void unknownSettingsAreReported(@TempDir Path dir) throws IOException {
		// D37: a misspelled name is reported (and logged as a warning naming the file), not silently ignored
		FileSource node = folder(dir);
		write(node.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nnickLenght=16\npingInterval=30s\nmotdFile=motd.txt\n");
		IrcNode n = IrcNode.open(node, null);
		assertEquals(List.of("motdFile", "nickLenght"), n.getUnknownSettings());
		assertEquals(9, n.getNickLength());
		assertEquals(30_000, n.getPingInterval());

		Properties p = nodeSettings();
		assertTrue(new IrcNode(p).getUnknownSettings().isEmpty());
		for (String name : IrcNode.KNOWN_SETTINGS) {
			p.setProperty(name, p.getProperty(name, name.equals("name") ? "irc.example.net" : "1"));
		}
		assertTrue(new IrcNode(p).getUnknownSettings().isEmpty());
	}

	// JUnit gives its folder as a Path; everything in it goes through FileSource (D31)
	private static FileSource folder(Path dir) throws IOException {
		return FileSourceFactory.getDefaultFactory().createFileSource(dir.toString());
	}

	private static void write(FileSource file, String text) throws IOException {
		try (java.io.OutputStream out = file.getOutputStream()) {
			out.write(text.getBytes(StandardCharsets.UTF_8));
		}
	}
}
