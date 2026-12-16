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

import java.nio.ByteBuffer;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;
import us.bringardner.parley.net.server.ParleySession;

/**
 * A client or link the hub gave the server: passes the hub's events to a {@link ClientSession}, and does what the hub
 * doesn't, the flood control by messages. A message that has to wait is kept (one at a time: reading is paused until it goes).
 */
final class HubClientProcessor implements HubProcessor {

	private final ClientSession session;
	private final HubTransport transport;
	// the message the throttle made wait; touched only by the hub's events, which never overlap
	private ByteBuffer held;

	HubClientProcessor(ClientSession session, HubConnection connection, ParleySession login) {
		this.session = session;
		this.transport = new HubTransport(connection, login);
	}

	@Override
	public void onConnect(HubConnection connection) {
		run(connection, () -> {
			session.opened(transport);
			transport.setIdleCheck(System.currentTimeMillis()+session.getNode().getPingInterval());
		});
	}

	@Override
	public void onMessage(HubConnection connection, Object message) {
		if( message == IrcHubDecoder.SKIPPED ) {
			return;
		}
		handle(connection, (ByteBuffer)message);
	}

	private void handle(HubConnection connection, ByteBuffer frame) {
		long wait = transport.admit(System.currentTimeMillis());
		if( wait > 0 ) {
			held = frame;
			transport.hold(wait);
			return;
		}
		run(connection, () -> session.received(frame));
	}

	@Override
	public void onIdle(HubConnection connection) {
		run(connection, session::idle);
	}

	@Override
	public void onDeadline(HubConnection connection) {
		long now = System.currentTimeMillis();
		if( transport.isHoldOver(now) ) {
			ByteBuffer frame = held;
			held = null;
			if( frame != null ) {
				handle(connection, frame);
			}
		}
		if( transport.isSessionDue(now) ) {
			run(connection, session::deadline);
		}
		if( transport.isIdleCheckDue(now) ) {
			checkIdle(connection, now);
		}
	}

	// The node's pingInterval of quiet is when the session asks whether the client is there; the check is then made again
	private void checkIdle(HubConnection connection, long now) {
		IrcNode node = session.getNode();
		if( node == null || !connection.isOpen() ) {
			return;
		}
		long interval = node.getPingInterval();
		long due = connection.getLastActivity()+interval;
		if( due <= now ) {
			run(connection, session::idle);
			due = now+interval;
		}
		transport.setIdleCheck(due);
	}

	@Override
	public void onError(HubConnection connection, Throwable error) {
		session.failed(connection, error);
		// the hub leaves a connection open after an error; the Nio server closed it
		connection.close();
	}

	@Override
	public void onClose(HubConnection connection) {
		held = null;
		session.closed();
	}

	// a handler that throws goes to onError, as it did on the Nio server
	private void run(HubConnection connection, ClientSession.Action action) {
		try {
			action.run();
		} catch (Exception e) {
			onError(connection, e);
		}
	}
}
