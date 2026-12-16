/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.irc.server;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;

import us.bringardner.parley.core.hub.HubDecoder;
import us.bringardner.parley.core.hub.HubFrame;
import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.io.compress.Compression;
import us.bringardner.parley.net.nio.InflatingDecoder;
import us.bringardner.parley.net.nio.LineFrameDecoder;

/**
 * Cuts the bytes of an IRC connection into lines for a hub, the same lines {@link IrcMessage#newDecoder()} finds: the
 * message of each frame is a {@link ByteBuffer} holding one line. A line that is too long is cut, which uses up bytes
 * without making a frame; that is a frame of {@link #SKIPPED}, so the hub drops those bytes. Each connection has its own.
 */
final class IrcHubDecoder implements HubDecoder {

	/** The message of a frame that only uses up bytes: ignore it */
	static final Object SKIPPED = new Object();

	private final LineFrameDecoder lines = IrcMessage.newDecoder();
	// Once the link is compressed (RFC 2813 section 5.3.1.1) what arrives is inflated first; the hub knows nothing of that
	private InflatingDecoder inflating;

	/**
	 * From the next bytes the hub gives, what arrives is compressed (DEFLATE): called when the session decides the link is
	 * compressed, after the last message that isn't, so the hub hasn't been asked for the bytes after it yet.
	 */
	void startCompression() {
		inflating = new InflatingDecoder(IrcMessage.newDecoder(), Compression.DEFLATE.newDecoder());
	}

	boolean isCompressed() {
		return inflating != null;
	}

	/**
	 * A compressed link's bytes are all used when they are inflated, which can make more than one line: the lines after the
	 * first are kept here, as the hub only asks for lines when it has bytes.
	 *
	 * @return the next line that is already inflated, or null
	 * @throws UncheckedIOException if the compressed bytes are damaged
	 */
	ByteBuffer drain() {
		InflatingDecoder d = inflating;
		if( d == null ) {
			return null;
		}
		try {
			return d.decode(ByteBuffer.allocate(0));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Free what the decompression holds */
	void close() {
		InflatingDecoder d = inflating;
		if( d != null ) {
			d.close();
		}
	}

	/** @throws UncheckedIOException (the cause is the IOException) when the bytes can't be a line */
	@Override
	public HubFrame decode(byte[] data, int length) {
		ByteBuffer in = ByteBuffer.wrap(data, 0, length);
		InflatingDecoder d = inflating;
		if( d != null ) {
			try {
				ByteBuffer line = d.decode(in);
				return new HubFrame(line != null ? line : SKIPPED, Math.max(1, length));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
		ByteBuffer line;
		try {
			line = lines.decode(in);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		if( line != null ) {
			return new HubFrame(line, Math.max(1, in.position()));
		}
		// no line yet; bytes the decoder dropped are gone from its input, so they are gone from the hub's
		return in.position() > 0 ? new HubFrame(SKIPPED, in.position()) : null;
	}
}
