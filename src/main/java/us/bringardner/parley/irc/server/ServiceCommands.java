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

import java.util.Arrays;

import us.bringardner.parley.irc.protocol.IrcMessage;
import us.bringardner.parley.irc.protocol.Masks;
import us.bringardner.parley.irc.protocol.Numeric;

/**
 * The service commands of stage 1 step (c) for one client (decision D49): SQUERY and SERVLIST (RFC
 * 2812 sections 3.5.1 and 3.5.2). A service registers with SERVICE, which {@link ClientSession}
 * handles because it is a way of registering.
 *
 * @author Tony Bringardner
 */
class ServiceCommands {

	private final ClientSession session;
	private final IrcNode node;

	ServiceCommands(ClientSession session, IrcNode node) {
		this.session = session;
		this.node = node;
	}

	private void numeric(Numeric numeric, String... params) {
		session.numeric(numeric, params);
	}

	/**
	 * RFC 2812 section 3.5.1: {@code SQUERY servicename text}. The text goes to the service as an
	 * SQUERY from the sender. {@code name@server} is accepted when the server is this one.
	 */
	void squery(IrcMessage msg) {
		if( msg.getParamCount() < 1 || msg.getParam(0).isEmpty() ) {
			numeric(Numeric.ERR_NORECIPIENT, "No recipient given (SQUERY)");
			return;
		}
		if( msg.getParamCount() < 2 || msg.getParam(1).isEmpty() ) {
			numeric(Numeric.ERR_NOTEXTTOSEND, "No text to send");
			return;
		}
		String target = msg.getParam(0);
		int at = target.indexOf('@');
		if( at >= 0 ) {
			String server = target.substring(at+1);
			target = target.substring(0, at);
			if( !node.getCaseMapping().equals(server, node.getName()) && node.findServer(server) == null ) {
				numeric(Numeric.ERR_NOSUCHSERVER, server, "No such server");
				return;
			}
			IrcUser named = node.findUser(target);
			if( named != null && named.isService() && !node.getCaseMapping().equals(server, named.getServerName(node.getName())) ) {
				numeric(Numeric.ERR_NOSUCHSERVICE, target, "No such service");
				return;
			}
		}
		IrcUser to = node.findUser(target);
		if( to == null || !to.isService() ) {
			numeric(Numeric.ERR_NOSUCHSERVICE, target, "No such service");
			return;
		}
		IrcUser u = session.getUser();
		u.touch();
		to.send(IrcMessage.of(u.getPrefix(), "SQUERY", Arrays.asList(to.getNickname(), msg.getParam(1))));
	}

	/**
	 * RFC 2812 section 3.5.1's SERVLIST: {@code SERVLIST [mask [type]]}. The services whose name
	 * matches the mask (all if there is none) and whose type is the one given (any if there is none).
	 */
	void servlist(IrcMessage msg) {
		String mask = msg.getParamCount() > 0 && !msg.getParam(0).isEmpty() ? msg.getParam(0) : "*";
		String type = msg.getParamCount() > 1 && !msg.getParam(1).isEmpty() ? msg.getParam(1) : "*";
		for (IrcUser s : node.getServices()) {
			IrcUser.ServiceInfo info = s.getService();
			if( Masks.matches(mask, s.getNickname(), node.getCaseMapping())
					&& (type.equals("*") || node.getCaseMapping().equals(type, info.getType())) ) {
				numeric(Numeric.RPL_SERVLIST, s.getNickname(), s.getServerName(node.getName()), info.getDistribution(), info.getType(), Integer.toString(s.getHopCount()), info.getInfo());
			}
		}
		numeric(Numeric.RPL_SERVLISTEND, mask, type, "End of service listing");
	}
}
