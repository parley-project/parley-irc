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
import java.net.SocketAddress;
import java.nio.ByteBuffer;

import us.bringardner.parley.io.compress.Compression;
import us.bringardner.parley.net.nio.INioConnection;
import us.bringardner.parley.net.server.LoginSession;

/** An {@link IrcTransport} on a connection the server dialed on parley-net's NioClient (a link to another server) */
final class NioTransport implements IrcTransport {

	private final INioConnection connection;

	NioTransport(INioConnection connection) {
		this.connection = connection;
	}

	@Override
	public SocketAddress getRemoteAddress() {
		return connection.getRemoteAddress();
	}

	@Override
	public void write(ByteBuffer data) throws IOException {
		connection.write(data);
	}

	@Override
	public long getPendingWriteBytes() {
		return connection.getPendingWriteBytes();
	}

	@Override
	public void close() {
		connection.close();
	}

	@Override
	public void closeAfterFlush() {
		connection.closeAfterFlush();
	}

	@Override
	public void startCompression() throws IOException {
		connection.startCompression(Compression.DEFLATE);
	}

	@Override
	public boolean isCompressed() {
		return connection.getCompression() != null;
	}

	@Override
	public void setInputThrottle(long penaltyMillis, long limitMillis) {
		connection.setInputThrottle(penaltyMillis, limitMillis);
	}

	@Override
	public void setDeadline(long millis) {
		connection.setDeadline(millis);
	}

	@Override
	public void clearDeadline() {
		connection.clearDeadline();
	}

	@Override
	public LoginSession getLogin() {
		return connection;
	}

	@Override
	public String toString() {
		return connection.toString();
	}
}
