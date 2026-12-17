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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;

/**
 * Stage 5, R3 (decisions D100, D106): the node's settings file is read the way every Parley settings file is, by core's
 * {@code BaseObject.readSettingsFile}: includes, variables, the file each setting is in, and the encoding it reads.
 */
class NodeSettingsFileTest {

	private static FileSource folder(Path dir) throws IOException {
		return FileSourceFactory.getDefaultFactory().createFileSource(dir.toString());
	}

	private static void write(FileSource file, byte[] bytes) throws IOException {
		try (OutputStream out = file.getOutputStream()) {
			out.write(bytes);
		}
	}

	private static void write(FileSource file, String text) throws IOException {
		write(file, text.getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void anIncludedFileGivesItsSettingsAndTheFileThatNamesItWins(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild("common.properties"), "network=SharedNet\nnickLength=12\nmaxChannels=7\n");
		write(root.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nparley.include=common.properties\nmaxChannels=20\n");
		IrcNode n = IrcNode.open(root, null);
		assertEquals("SharedNet", n.getNetwork());
		assertEquals(12, n.getNickLength());
		assertEquals(20, n.getMaxChannels(), "the setting after the include wins");
		assertTrue(n.getUnknownSettings().isEmpty(), "the include setting is not a setting of the node: "+n.getUnknownSettings());
	}

	@Test
	void aVariableInTheNameOfAnIncludeIsReplaced(@TempDir Path dir) throws IOException {
		// core replaces ${name} in the name of an include only; a value that has ${ stays as it is
		FileSource root = folder(dir);
		write(root.getChild("common.properties"), "network=SharedNet\n");
		write(root.getChild(IrcNode.SETTINGS_FILE), "which=common\nname=irc.example.net\nparley.include=${which}.properties\n"
				+ "adminLocation1=cost ${not a variable}\n");
		IrcNode n = IrcNode.open(root, null);
		assertEquals("SharedNet", n.getNetwork());
		assertEquals("cost ${not a variable}", n.getProperty(IrcNode.PROPERTY_ADMIN_LOCATION_1));
	}

	@Test
	void anUnknownSettingInAnIncludedFileIsReported(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild("common.properties"), "nickLenght=12\n");
		write(root.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nparley.include=common.properties\n");
		IrcNode n = IrcNode.open(root, null);
		assertEquals(List.of("nickLenght"), n.getUnknownSettings());
	}

	/** Decision T68: a node needs no settings file, and without a name it is irc.localhost */
	@Test
	void aFolderWithoutASettingsFileIsANodeWithTheDefaults(@TempDir Path dir) throws IOException {
		IrcNode n = IrcNode.open(folder(dir), null);
		assertEquals(IrcNode.DEFAULT_NAME, n.getName());
		assertEquals("irc.localhost", n.getName());
		assertEquals(IrcNode.DEFAULT_REGISTRATION_TIMEOUT, n.getRegistrationTimeout());
	}

	@Test
	void aSettingsFileWithoutANameGivesTheDefaultName(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild(IrcNode.SETTINGS_FILE), "network=SharedNet\n");
		IrcNode n = IrcNode.open(root, null);
		assertEquals("irc.localhost", n.getName());
		assertEquals("SharedNet", n.getNetwork());
	}

	@Test
	void aFolderThatDoesNotExistStillStopsTheNode(@TempDir Path dir) throws IOException {
		FileSource gone = folder(dir).getChild("not-here");
		IOException e = assertThrows(IOException.class, () -> IrcNode.open(gone, null));
		assertTrue(e.getMessage().contains("not-here"), e.getMessage());
	}

	@Test
	void aMissingIncludeStopsTheNodeAndNamesTheFile(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nparley.include=nothing-here.properties\n");
		IOException e = assertThrows(IOException.class, () -> IrcNode.open(root, null));
		assertTrue(e.getMessage().contains("nothing-here.properties"), e.getMessage());
	}

	@Test
	void aVariableInAnIncludeNameThatHasNoValueStopsTheNode(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild(IrcNode.SETTINGS_FILE), "name=irc.example.net\nparley.include=${no.such.setting.anywhere}.properties\n");
		IOException e = assertThrows(IOException.class, () -> IrcNode.open(root, null));
		assertTrue(e.getMessage().contains("no.such.setting.anywhere"), e.getMessage());
	}

	@Test
	void aByteOrderMarkIsNotPartOfTheFirstName(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild(IrcNode.SETTINGS_FILE), "﻿name=irc.example.net\n");
		IrcNode n = IrcNode.open(root, null);
		assertEquals("irc.example.net", n.getName());
		assertTrue(n.getUnknownSettings().isEmpty());
	}

	@Test
	void aFileThatIsNotUtf8IsReadAsLatin1(@TempDir Path dir) throws IOException {
		FileSource root = folder(dir);
		write(root.getChild(IrcNode.SETTINGS_FILE),
				"name=irc.example.net\nadminLocation1=Café\n".getBytes(StandardCharsets.ISO_8859_1));
		IrcNode n = IrcNode.open(root, null);
		assertEquals("Café", n.getProperty(IrcNode.PROPERTY_ADMIN_LOCATION_1));
	}
}
