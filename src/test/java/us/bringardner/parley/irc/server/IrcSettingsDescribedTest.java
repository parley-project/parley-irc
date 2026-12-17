package us.bringardner.parley.irc.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.setting.SettingType;

/** An application that asks an IrcServer for its settings gets the IRC ones with the ones every Parley server has. */
class IrcSettingsDescribedTest {

	private final IrcServer server = new IrcServer(IrcServer.PROPERTY_PREFIX, 0);

	private SettingDescriptor describe(String key) {
		for (SettingDescriptor d : server.getSettingDescriptors()) {
			if( d.getKey().equals(key) ) {
				return d;
			}
		}
		return null;
	}

	private List<SettingProblem> check(String key, String value) {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName(key), value);
		return server.validateSettings(m);
	}

	@Test
	void theIrcSettingsAreDescribedAlongsideTheFrameworksOnes() {
		String[] mine = { IrcServer.PROPERTY_PASSWORD, IrcServer.PROPERTY_NUMERIC_005, IrcServer.PROPERTY_LINKS,
				IrcServer.PROPERTY_LINK_RETRY, IrcServer.PROPERTY_LINK_RETRY_MAX, IrcServer.PROPERTY_LINK_COMPRESSION };
		for (String key : mine) {
			SettingDescriptor d = describe(key);
			assertNotNull(d, key+" is described");
			assertNotNull(d.getLabel(), key+" has a label");
			assertFalse(d.getDescription() == null || d.getDescription().isEmpty(), key+" has a description");
		}
		assertNotNull(describe("port"), "and the settings every Parley server has");
		assertNotNull(describe("maxConnections"), "and the settings every Parley server has");
		assertEquals(SettingType.SECRET, describe(IrcServer.PROPERTY_PASSWORD).getType());
		assertEquals(SettingType.CHOICE, describe(IrcServer.PROPERTY_NUMERIC_005).getType());
		assertEquals(List.of("isupport", "bounce"), describe(IrcServer.PROPERTY_NUMERIC_005).getAllowed());
		assertEquals("30", describe(IrcServer.PROPERTY_LINK_RETRY).getDefaultValue());
		assertEquals("600", describe(IrcServer.PROPERTY_LINK_RETRY_MAX).getDefaultValue());
		assertEquals("false", describe(IrcServer.PROPERTY_LINK_COMPRESSION).getDefaultValue());
	}

	/** Decision T65: the data store setting is the one AbstractNetServer describes, so a page can show it */
	@Test
	void theDataStoreIsDescribedSoAnApplicationCanSetIt() {
		SettingDescriptor d = describe(IrcServer.PROPERTY_DATA_STORE);
		assertNotNull(d, "the data store is described");
		assertEquals(SettingType.TEXT, d.getType());
		assertEquals("", d.currentValue(), "none until the application gives one");
	}

	@Test
	void aServerThatWasNotGivenThemHasTheDefaults() {
		assertEquals("isupport", describe(IrcServer.PROPERTY_NUMERIC_005).currentValue());
		assertEquals("30", describe(IrcServer.PROPERTY_LINK_RETRY).currentValue());
		assertEquals("", describe(IrcServer.PROPERTY_PASSWORD).currentValue());
		assertEquals("", describe(IrcServer.PROPERTY_LINKS).currentValue());
	}

	@Test
	void whatAnApplicationGivesIsWhatTheServerUses() {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName(IrcServer.PROPERTY_NUMERIC_005), "bounce");
		m.put(server.propertyName(IrcServer.PROPERTY_LINK_RETRY), "45");
		m.put(server.propertyName(IrcServer.PROPERTY_LINKS), "irc2.example, irc3.example");
		m.put(server.propertyName(IrcServer.PROPERTY_LINK_COMPRESSION), "true");
		assertTrue(server.validateSettings(m).isEmpty());
		server.applySettings(m);
		assertEquals("bounce", server.setting(IrcServer.PROPERTY_NUMERIC_005, "isupport"));
		assertEquals("45", server.setting(IrcServer.PROPERTY_LINK_RETRY, "30"));
		assertEquals("irc2.example, irc3.example", server.setting(IrcServer.PROPERTY_LINKS, null));
		assertEquals("true", server.setting(IrcServer.PROPERTY_LINK_COMPRESSION, "false"));
		assertEquals("bounce", describe(IrcServer.PROPERTY_NUMERIC_005).currentValue());
	}

	@Test
	void theServerRefusesWhatItCanNotUse() {
		assertEquals(1, check(IrcServer.PROPERTY_NUMERIC_005, "both").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY, "soon").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY, "0").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_RETRY_MAX, "-5").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINK_COMPRESSION, "maybe").size());
		// a password is a reference, never the password
		assertEquals(1, check(IrcServer.PROPERTY_PASSWORD, "hunter2").size());
		assertTrue(check(IrcServer.PROPERTY_PASSWORD, "@env:IRC_PASSWORD").isEmpty());
		assertTrue(check(IrcServer.PROPERTY_PASSWORD, "").isEmpty());
		// the links are server names
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "good.example,not a name").size());
		assertTrue(check(IrcServer.PROPERTY_LINKS, "irc2.example").isEmpty());
		assertTrue(check(IrcServer.PROPERTY_LINKS, "").isEmpty());
	}

	@Test
	void theLinksAreRecordsWithTheFieldsOfALink() {
		SettingDescriptor links = describe(IrcServer.PROPERTY_LINKS);
		assertEquals(SettingType.RECORDS, links.getType());
		List<String> keys = new java.util.ArrayList<String>();
		for (SettingDescriptor f : links.getFields()) {
			keys.add(f.getKey());
		}
		assertEquals(List.of("name", "host", "port", "secure", "password", "autoConnect"), keys);
		assertTrue(check(IrcServer.PROPERTY_LINKS, "name=irc2.example,host=10.0.0.2,port=6697,secure=true,password=@env:LINK,autoConnect=true;name=irc3.example,host=h3").isEmpty());
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "name=irc2.example").size(), "a host is needed");
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "name=irc2.example,host=h,port=99999").size());
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "name=not a name,host=h").size(), "the server says a name is not a server name");
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "name=irc2.example,host=h,password=hunter2").size(), "a password is a reference");
		assertEquals(1, check(IrcServer.PROPERTY_LINKS, "name=a.example,host=h;name=A.example,host=h").size(), "a name once");
	}

	@Test
	void linksGivenAsRecordsAreTheOnesTheServerMayDial() throws Exception {
		Map<String, String> m = new HashMap<String, String>();
		m.put(server.propertyName(IrcServer.PROPERTY_LINKS),
				"name=irc2.example,host=127.0.0.1,port=7000,secure=true,autoConnect=false;name=irc3.example,host=h3");
		assertTrue(server.validateSettings(m).isEmpty());
		server.applySettings(m);
		LinkDialer dialer = new LinkDialer(server);
		try {
			assertEquals(List.of("irc2.example", "irc3.example"), dialer.names());
			LinkDialer.Target two = dialer.find("irc2.example");
			assertEquals("127.0.0.1", two.host);
			assertEquals(7000, two.port);
			assertTrue(two.secure);
			assertFalse(two.autoConnect);
			LinkDialer.Target three = dialer.find("irc3.example");
			assertEquals(IrcServer.DEFAULT_PORT, three.port, "the port the protocol uses when none is given");
			assertFalse(three.secure);
		} finally {
			dialer.close();
		}
	}

	@Test
	void theOlderListOfNamesWithLinkSettingsIsStillRead() throws Exception {
		System.setProperty("parley.irc.links", "old.example");
		System.setProperty("parley.irc.link.old.example.host", "10.1.1.1");
		System.setProperty("parley.irc.link.old.example.port", "7001");
		try {
			LinkDialer dialer = new LinkDialer(new IrcServer(IrcServer.PROPERTY_PREFIX, 0));
			try {
				assertEquals(List.of("old.example"), dialer.names());
				assertEquals(7001, dialer.find("old.example").port);
			} finally {
				dialer.close();
			}
			assertTrue(check(IrcServer.PROPERTY_LINKS, "old.example,other.example").isEmpty());
			assertEquals(1, check(IrcServer.PROPERTY_LINKS, "old.example,not a name").size());
		} finally {
			System.clearProperty("parley.irc.links");
			System.clearProperty("parley.irc.link.old.example.host");
			System.clearProperty("parley.irc.link.old.example.port");
		}
	}
}
