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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import us.bringardner.parley.net.nio.IFrameDecoder;

/**
 * The compression of a server link (RFC 2813 section 5.3.1.1: zlib, RFC 1950, with DEFLATE, RFC 1951), decision D96. Each
 * direction is one zlib stream, started after the last message that isn't compressed. A message is flushed with SYNC_FLUSH, so
 * the peer can read it at once.
 * <p>
 * {@link Out} compresses what is sent, and {@link In} is a frame decoder that inflates the input and gives it to the decoder
 * that splits messages.
 *
 * @author Tony Bringardner
 */
final class LinkCompression {

	private LinkCompression() {
	}

	/** The most inflated bytes held without a whole message in them: more than a message can be (a flood of zeros) is an error */
	static final int MAX_PENDING = 64*1024;

	/** The sending side: one deflater, used one thread at a time by the caller */
	static final class Out {
		private final Deflater deflater = new Deflater();
		private final byte[] buffer = new byte[8192];

		/** @return the compressed form of what is sent, flushed so that the peer can inflate all of it */
		ByteBuffer compress(ByteBuffer plain) {
			byte[] in = new byte[plain.remaining()];
			plain.get(in);
			deflater.setInput(in);
			java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(in.length/2+32);
			int n;
			do {
				n = deflater.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH);
				out.write(buffer, 0, n);
			} while( n == buffer.length );
			return ByteBuffer.wrap(out.toByteArray());
		}

		void end() {
			deflater.end();
		}
	}

	/** The receiving side: inflates the bytes it is given and splits the result into messages with {@code inner} */
	static final class In implements IFrameDecoder {
		private final Inflater inflater = new Inflater();
		private final IFrameDecoder inner;
		private final byte[] buffer = new byte[8192];
		private ByteBuffer plain = ByteBuffer.allocate(1024);
		private boolean ended;

		In(IFrameDecoder inner) {
			this.inner = inner;
			plain.flip();
		}

		@Override
		public synchronized ByteBuffer decode(ByteBuffer in) throws IOException {
			if( ended ) {
				return null;
			}
			while( true ) {
				ByteBuffer frame = inner.decode(plain);
				if( frame != null ) {
					return frame;
				}
				if( plain.remaining() >= MAX_PENDING ) {
					throw new IOException("Compressed input has no end of message in "+MAX_PENDING+" bytes");
				}
				if( !inflate(in) ) {
					return null;
				}
			}
		}

		/** @return true if more plain bytes were made from the input */
		private boolean inflate(ByteBuffer in) throws IOException {
			if( inflater.needsInput() ) {
				if( !in.hasRemaining() ) {
					return false;
				}
				byte[] chunk = new byte[Math.min(in.remaining(), 4096)];
				in.get(chunk);
				inflater.setInput(chunk);
			}
			try {
				int n = inflater.inflate(buffer);
				if( n == 0 ) {
					if( inflater.finished() ) {
						throw new IOException("The compressed stream ended");
					}
					return inflater.needsInput() ? inflate(in) : false;
				}
				// keep what is not read yet and add what was inflated
				ByteBuffer next = ByteBuffer.allocate(plain.remaining()+n+256);
				next.put(plain);
				next.put(buffer, 0, n);
				next.flip();
				plain = next;
				return true;
			} catch (DataFormatException e) {
				throw new IOException("Bad compressed input: "+e.getMessage(), e);
			}
		}

		synchronized void end() {
			ended = true;
			inflater.end();
		}
	}
}
