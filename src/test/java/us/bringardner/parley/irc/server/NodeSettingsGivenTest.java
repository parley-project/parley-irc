package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.files.FileSource;

/** The settings of the node are settings of the server too: they win over the node's settings file, and a restart picks them up */
class NodeSettingsGivenTest {

	@TempDir
	Path dir;

	private FileSource folder() throws Exception {
		return FileSource.of(dir.toFile().getAbsolutePath());
	}

	private void file(String text) throws Exception {
		Files.write(dir.resolve("node.properties"), text.getBytes(StandardCharsets.UTF_8));
	}

	private final IrcServer server = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);

	private SettingDescriptor describe(String key) {
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			if( d.getKey().equals(key) ) {
				return d;
			}
		}
		return null;
	}

	@Test
	void everySettingTheNodeKnowsIsDescribedByTheServerOnce() {
		for (String name : IrcNode.KNOWN_SETTINGS) {
			SettingDescriptor d = describe(IrcServer.NODE_PREFIX + name);
			assertNotNull(d, name + " is described");
			assertFalse(d.getLabel() == null || d.getLabel().isEmpty(), name);
			assertFalse(d.getDescription() == null || d.getDescription().isEmpty(), name);
		}
		long count = server.getSettingDescriptors().stream().filter(d -> d.getKey().startsWith(IrcServer.NODE_PREFIX)).count();
		assertEquals(IrcNode.KNOWN_SETTINGS.size(), count, "no more and no fewer than the node knows");
		assertFalse(describe("node.name").isAdvanced(), "the name is one of the first");
		assertTrue(describe("node.floodLimit").isAdvanced());
	}

	@Test
	void theDefaultsShownAreWhatTheNodeDoesWithNoValue() throws Exception {
		IrcNode n = new IrcNode(new java.util.Properties());
		assertEquals(String.valueOf(n.getNickLength()), describe("node.nickLength").getDefaultValue());
		assertEquals(String.valueOf(IrcNode.DEFAULT_MAX_CHANNELS), describe("node.maxChannels").getDefaultValue());
		assertEquals(n.getRegistrationTimeout(), us.bringardner.parley.core.util.Durations.parse(describe("node.registrationTimeout").getDefaultValue()));
		assertEquals(n.getPingInterval(), us.bringardner.parley.core.util.Durations.parse(describe("node.pingInterval").getDefaultValue()));
		assertEquals(n.getPingTimeout(), us.bringardner.parley.core.util.Durations.parse(describe("node.pingTimeout").getDefaultValue()));
		assertEquals(n.getFloodPenalty(), us.bringardner.parley.core.util.Durations.parse(describe("node.floodPenalty").getDefaultValue()));
		assertEquals(n.getFloodLimit(), us.bringardner.parley.core.util.Durations.parse(describe("node.floodLimit").getDefaultValue()));
	}

	@Test
	void theNameStartsAsIrcInThePrimaryDomainAndMustBeGiven() {
		SettingDescriptor d = describe("node.name");
		assertEquals("irc.${primaryDomain}", d.getDefaultValue(), "the administration puts its primary domain in");
		assertTrue(d.isRequired());
	}

	/** Decision (Dec 18 2026, T222): one value for each server, so a group of servers can't share them */
	@Test
	void theNameAndTheLinksAreOneValueForEachServer() {
		java.util.TreeSet<String> own = new java.util.TreeSet<String>();
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			if( !d.isSharable() ) {
				own.add(d.getKey());
			}
		}
		assertEquals(new java.util.TreeSet<String>(List.of("port", "listeners", "node.name", "links")), own);
	}

	@Test
	void aNameThatIsNotAHostNameIsRefused() {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName("node.name"), "localname");
		List<SettingProblem> p = server.validateSettings(m);
		assertTrue(p.stream().anyMatch(x -> x.getKey().equals(server.propertyName("node.name"))), p.toString());
		m.put(server.propertyName("node.name"), "irc.example.com");
		assertTrue(server.validateSettings(m).stream().noneMatch(x -> x.getKey().equals(server.propertyName("node.name"))));
	}

	@Test
	void whatTheServerIsGivenWinsOverTheFileAndTheFileFillsTheRest() throws Exception {
		file("name=file.example.com\nnetwork=FileNet\n");
		IrcNode n = IrcNode.open(folder(), null, Map.of("name", "given.example.com"));
		try {
			assertEquals("given.example.com", n.getName());
			assertEquals("FileNet", n.getNetwork());
		} finally {
			IrcNode.release(n);
		}
	}

	@Test
	void emptyOnesAreNotGivenSoTheFileKeepsItsValue() throws Exception {
		file("name=file.example.com\n");
		IrcNode n = IrcNode.open(folder(), null, Map.of("name", "  "));
		try {
			assertEquals("file.example.com", n.getName());
		} finally {
			IrcNode.release(n);
		}
	}

	@Test
	void serversThatShareAFolderShareTheNodeAndItGoesWhenTheLastOneReleasesIt() throws Exception {
		file("name=one.example.com\n");
		IrcNode a = IrcNode.open(folder(), null);
		IrcNode b = IrcNode.open(folder(), null);
		assertSame(a, b);
		IrcNode.release(a);
		assertSame(a, IrcNode.open(folder(), null), "one server still has it");
		IrcNode.release(a);
		IrcNode.release(a);
		file("name=two.example.com\n");
		IrcNode c = IrcNode.open(folder(), null);
		try {
			assertNotSame(a, c, "made again once nobody had it");
			assertEquals("two.example.com", c.getName(), "from what the file says now");
		} finally {
			IrcNode.release(c);
		}
	}

	@Test
	void aServerThatStartsAgainGetsTheSettingsItIsGivenThen() throws Exception {
		file("name=file.example.com\n");
		IrcServer s = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);
		s.setDataStore(folder());
		describeSetter(s, "node.name").accept("first.example.com");
		s.prepareToStart();
		assertEquals("first.example.com", s.getNode().getName());
		s.stop();
		assertEquals(null, s.getNode(), "it let the node go");
		describeSetter(s, "node.name").accept("second.example.com");
		s.prepareToStart();
		try {
			assertEquals("second.example.com", s.getNode().getName());
		} finally {
			s.stop();
		}
	}

	private static java.util.function.Consumer<String> describeSetter(IrcServer s, String key) {
		for (SettingDescriptor d : s.getSettingDescriptors()) {
			if( d.getKey().equals(key) ) {
				return v -> d.apply(v);
			}
		}
		throw new IllegalArgumentException(key);
	}
}
