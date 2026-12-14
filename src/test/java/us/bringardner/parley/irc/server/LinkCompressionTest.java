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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.irc.protocol.IrcMessage;

/**
 * The compression of a link (RFC 2813 section 5.3.1.1, decision D96) without a connection.
 */
class LinkCompressionTest {

	private static String text(ByteBuffer b) {
		return StandardCharsets.UTF_8.decode(b).toString();
	}

	@Test
	void whatIsCompressedComesOutAsTheSameMessagesEvenWhenItIsFedInPieces() throws IOException {
		LinkCompression.Out out = new LinkCompression.Out();
		LinkCompression.In in = new LinkCompression.In(IrcMessage.newDecoder());
		try {
			ByteBuffer wire = ByteBuffer.allocate(1 << 16);
			for (int i = 0; i < 50; i++) {
				wire.put(out.compress(ByteBuffer.wrap((":a PRIVMSG b :message number "+i+"\r\n").getBytes(StandardCharsets.UTF_8))));
			}
			wire.flip();
			int n = 0;
			// three bytes at a time
			ByteBuffer feed = ByteBuffer.allocate(3);
			feed.flip();
			while( n < 50 ) {
				ByteBuffer frame = in.decode(feed);
				if( frame != null ) {
					assertEquals(":a PRIVMSG b :message number "+n, text(frame));
					n++;
				} else if( wire.hasRemaining() ) {
					ByteBuffer next = ByteBuffer.allocate(feed.remaining()+3);
					next.put(feed);
					for (int i = 0; i < 3 && wire.hasRemaining(); i++) {
						next.put(wire.get());
					}
					next.flip();
					feed = next;
				} else {
					break;
				}
			}
			assertEquals(50, n);
			assertNull(in.decode(feed));
		} finally {
			out.end();
			in.end();
		}
	}

	@Test
	void aStreamThatInflatesToMoreThanIsHeldWithoutAMessageIsRefused() throws IOException {
		LinkCompression.Out out = new LinkCompression.Out();
		// an inner decoder that never finds a message, so what is inflated is only held
		LinkCompression.In in = new LinkCompression.In(buffer -> null);
		try {
			byte[] xs = new byte[4*1024*1024];
			java.util.Arrays.fill(xs, (byte) 'x');
			ByteBuffer wire = out.compress(ByteBuffer.wrap(xs));
			assertThrows(IOException.class, () -> {
				while( true ) {
					in.decode(wire);
				}
			});
		} finally {
			out.end();
			in.end();
		}
	}

	@Test
	void garbageIsAnError() {
		LinkCompression.In in = new LinkCompression.In(IrcMessage.newDecoder());
		try {
			assertThrows(IOException.class, () -> in.decode(ByteBuffer.wrap("this is not zlib at all\r\n".getBytes(StandardCharsets.UTF_8))));
		} finally {
			in.end();
		}
	}
}
