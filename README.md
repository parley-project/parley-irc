# parley-irc

Internet Relay Chat for **Parley**, a family of Java libraries for implementing internet protocols:
an IRC server, its links to other servers, and a client, built on `parley-net`'s non-blocking `nio`
package.

It is being built in stages, newest RFCs first:

1. RFC 2812 (client protocol) with the basics of RFC 2811 (channels) and RFC 7194 (TLS on port 6697)
2. RFC 2811 (channel management) in full
3. RFC 2813 (server protocol) and RFC 2810 (architecture)
4. RFC 1459, checked requirement by requirement; where the RFCs differ, the most recent one is followed
5. A review of what the framework (parley-core, parley-net, parley-io) already offers, and the move onto it

**Status:** the shared protocol package (stage 0), the server's registration (stage 1, step a),
channels and messages (step b), and the query commands (step c, first part: AWAY, ISON, USERHOST,
WHO, WHOIS, WHOWAS, VERSION, TIME, ADMIN, INFO, STATS and WALLOPS) and the operator commands OPER
and KILL, the service commands (SERVICE, SQUERY and SERVLIST) and messages to server and host masks, and the client (step d): the `IrcClient` library and the
terminal client `pirc`, then TLS, the server's `main` and the launcher (step e), which finish stage 1. Stage 2 (RFC 2811 in full) has begun: the `e` and `I` lists, the `+` channels the `!` safe channels and the modes `a` and `q`. Stage 3 (servers, RFC 2810 and 2813) is done: the link handshake and its TLS, the table of servers, the users of other servers and their channels, services across links, the delays after a split with mode `r`, dialing other servers, CONNECT and SQUIT, and compressed links. Stage 4 (RFC 1459 checked requirement by requirement) is done. Stage 5 (the framework review) is done: link compression, the input throttle that is flood control, the expiring caches behind the split delays, retry back-off for links and the settings file all come from parley-core, parley-net and parley-io. The server is tested against a scripted peer (`Stage3InteropTest`) and against a real ngIRCd 26.1, both ways, with link compression, over TLS, and with a second ngIRCd behind the first (`NgircdInteropTest`, skipped when `ngircd` is not installed).

| Package | What it holds |
|---|---|
| `us.bringardner.parley.irc.protocol` | Messages and prefixes, numeric replies, the line decoder, case mapping, wildcard masks, name syntax |
| `us.bringardner.parley.irc.server` | The server: the node, its servers, client sessions, users and channels |
| `us.bringardner.parley.irc.client` | The client: `IrcClient` and its `IrcListener`, and the terminal client `Pirc` |

## The protocol package

- `IrcMessage` parses and writes messages (RFC 2812 section 2.3.1): an optional prefix, a command
  and up to 15 parameters. `toBytes()` gives at most 512 bytes with the CR LF, cutting the last
  parameter (never inside a character) when a message is too long.
- `IrcMessage.newDecoder()` splits a connection's input into messages: parley-net's
  `LineFrameDecoder` set up for IRC, so CR LF, CR and LF all end a message, empty messages are
  skipped, and a message over 512 bytes is cut.
- The RFCs name no character set; messages are read as UTF-8, or as ISO-8859-1 when they aren't
  valid UTF-8 (parley-io's `IoUtils.decodeUtf8OrLatin1`), and written as UTF-8.
- `Numeric` names every reply in RFC 2812 (RFC 1459's are all among them), plus `RPL_ISUPPORT`,
  the meaning modern clients give 005 (RFC 2812 calls it `RPL_BOUNCE`).
- `CaseMapping` compares names the RFCs' way, where `{}|^` are the lower case of `[]\~`;
  `Masks` matches wildcard masks (`*`, `?`, `\` to escape) with parley-core's `Wildcards`;
  `IrcSyntax` checks nicknames,
  channel names, user names and channel keys.

```java
IrcMessage m = IrcMessage.parse(":tony!tb@host.example.net PRIVMSG #parley :hello there");
m.getPrefix().getNickname();   // "tony"
m.getCommand();                // "PRIVMSG"
m.getParam(1);                 // "hello there"

IrcMessage reply = IrcMessage.numeric(Prefix.server("irc.example.net"),
        Numeric.ERR_NOSUCHNICK, "tony", "bob", "No such nick/channel");
reply.toLine();                // ":irc.example.net 401 tony bob :No such nick/channel"
```

## The server

An `IrcNode` is what RFC 2812 calls a server: its name, its users and (soon) its channels. Each
`IrcServer` is a Parley server on parley-net's `NioServer`, like `SmtpServer`: a deployment may run
several, each on its own port with its own settings, and TLS is one of those settings. Servers in
one JVM that are given the same DataStore share the node, so a nickname taken on one is taken on
the other.

All of a server's storage is in its DataStore (the `dataStore` setting, a path or a `filesource:`
URL): the node's folder is the DataStore, and its settings are in `node.properties` at its root.
The other files the node keeps (the MOTD now) are named by its settings. The data store is required: a
server can't start without one, and the application that runs the server gives it. The folder needs no
`node.properties`: without one, or without a `name` in it, the node is called `irc.localhost` and the log
says so.

```properties
# node.properties, in the node's folder (names have no prefix here)
name=irc.example.net
description=Parley IRC
network=ParleyNet
# a path inside the DataStore, or a filesource: URL used as it is
motd=motd.txt
nickLength=9
registrationTimeout=60s
pingInterval=2m
pingTimeout=2m
# flood control (RFC 2812 section 5.8): each message moves the client's timer on by
# floodPenalty; while it is more than floodLimit ahead, the message waits (parley-net's input throttle)
floodPenalty=2s
floodLimit=10s
maxSendQueue=1048576
# the most channels a user may be on at once (sent as CHANLIMIT)
maxChannels=10
# how many departed nicknames WHOWAS remembers (0 turns it off)
whowasSize=100
# how many nicknames, and how many channels, the split delays (nickDelay, channelDelay) can keep at once;
# when it is full the entry used least recently is dropped, which ends that delay early
reservationLimit=10000
# what ADMIN shows: two lines about the location and a contact address; none set gives 423
adminLocation1=Somewhere, USA
adminLocation2=Machine room 1
adminEmail=irc@example.net
```

A name the node doesn't know (a misspelling such as `nickLenght`) is logged as a warning naming
the file, and ignored; `IrcNode.getUnknownSettings()` lists them.

```properties
# the server's settings
parley.irc.port=6667
# the node's folder, holding node.properties
parley.irc.dataStore=/etc/parley/irc
# optional: where the password PASS must give is kept (@keychain:, @file:, @env:);
# never the password itself: a plain value stops the server from starting
parley.irc.password=@keychain:parley/irc
# isupport (default) sends RPL_ISUPPORT; bounce keeps 005 for RFC 2812's RPL_BOUNCE
parley.irc.numeric005=isupport
# optional: the user registry OPER logs in against (a user who holds the admin permission
# there becomes an IRC operator, and a service registers with its name and password);
# without one the server starts with no operators and OPER is refused
parley.irc.authenticationProvider=us.bringardner.parley.net.server.PropertiesUserRegistry
```

```java
IrcServer server = new IrcServer();      // reads parley.irc.*
server.startAndWait(5000);
```

A wrong PASS is a refused login to the framework (`refuseLogin`): the reply is delayed by
`loginFailureDelay`, and an address that keeps failing is banned (`loginBanFailures`), as for every
other Parley server. The server then sends 464 and closes the link.

A client registers with NICK and USER (and PASS first when the server has a password); USER
takes RFC 2812's form (`USER tb 8 * :Tony B`, where 8 sets +i and 4 sets +w) or RFC 1459's
(`USER tb host server :Tony B`). The server then sends 001-004, 005, the LUSERS replies and the
MOTD (or 422). It answers PING, LUSERS, MOTD and MODE for the user's own modes (`i`, `w`, `s`,
`r` set only, `o`/`O` given up only); anything else gets 421 for now, CAP included. Clients get
no host name lookup: the host is the address they connect from.

### Channels and messages

Channels are `#` (network-wide) and `&` (this server's); `+` and `!` channels come with RFC 2811
in full. The first user to JOIN a channel is its operator, and the channel goes when its last
member leaves. The server handles JOIN (keys, and `JOIN 0` to leave every channel), PART, TOPIC,
NAMES, LIST, INVITE, KICK, PRIVMSG and NOTICE, and MODE for channels:

| Mode | Meaning |
|---|---|
| `o` / `v` | channel operator / voice, given to a member by nickname |
| `b` | ban mask (`nick` means `nick!*@*`); `MODE #chan b` lists them |
| `e` | exception mask: a user who matches one is not held back by a ban (RFC 2811 4.3.1); `MODE #chan e` lists them |
| `I` | invitation mask: a user who matches one may join an invite-only channel (RFC 2811 4.3.2); `MODE #chan I` lists them |
| `k` / `l` | the key JOIN must give / the most members |
| `i` | invite only: an operator's INVITE lets a user in |
| `m` | moderated: only operators and voiced members speak |
| `n` | no messages from users not on the channel |
| `t` | only operators change the topic |
| `p` / `s` | private / secret |

A MODE makes at most three changes that take a parameter. To someone not on it, a secret channel
acts as if it doesn't exist; a private one is listed by LIST as `Prv` with no topic and left out
of a NAMES with no parameter. Invisible users (`+i`) show in NAMES only to people on the same
channel. A user's NICK and QUIT go to everyone on their channels, once each; a connection that
ends without QUIT sends QUIT with the reason (a ping timeout, for example).

## The client

`IrcClient` is built on parley-net's `NioClient` (one reactor thread reads; writes can come from any
thread). Set the host, nickname and (for TLS) `setSecure(true)`, add an `IrcListener`, and call
`connect()`, which returns once the server has registered the client.

```java
try (IrcClient irc = new IrcClient()) {
    irc.setHost("irc.example.net");
    irc.setNick("tony");
    irc.addListener(new IrcListener() {
        public void onPrivmsg(Prefix from, String target, String text) {
            System.out.println(from.getNickname()+": "+text);
        }
    });
    irc.connect();
    irc.join("#talk");
    irc.privmsg("#talk", "hello");
}
```

- It answers PING, and a nickname in use while registering is replaced by the next of
  `setAlternateNicks(...)`, then by the nickname with `_` added (three times).
- It knows its nickname, and the channels it is on with their topics and members (`getMembers`,
  `getMemberPrefixes`, `getTopic`), following JOIN, PART, KICK, QUIT, NICK, TOPIC, NAMES and MODE.
- `privmsg` and `notice` split text at line breaks and cut a long line into messages of at most
  400 bytes, never inside a character; `action` sends a CTCP ACTION.
- Listener methods are called one at a time on the connection's thread: don't block in one.

`pirc` is the terminal client:

```
pirc [-s] [-p port] [-n nick] [-u user] [-r realname] [-w password] [-j #chan,#chan] [--no-verify] host
```

Text goes to the current target (the last channel joined, or `/query nick`); commands start with
`/`: `/join /part /msg /me /notice /nick /query /topic /names /list /who /whois /away /invite
/kick /mode /oper /quit /raw /help`; any other command is sent to the server as it is.

## Running the server

`us.bringardner.parley.irc.server.IrcMain` runs the server as a service, through parley-net's
`ServerMain`: settings files named on the command line, the usual start-up checks, stop on SIGTERM,
exit code 1 when it can't start.

```
java -cp ... us.bringardner.parley.irc.server.IrcMain /etc/parley/irc.properties
```

```
# /etc/parley/irc.properties
parley.irc.dataStore=/var/lib/parley/irc            # holds node.properties (the node's name, MOTD ...)
parley.irc.authenticationProvider=us.bringardner.parley.net.server.PropertiesUserRegistry

# IRC over TLS (RFC 7194) is the same server with these set (6697 is the port RFC 7194 names)
#parley.irc.secure=true
#parley.irc.port=6697
#parley.irc.keyStoreName=/etc/parley/irc.p12
#parley.irc.keyStoreType=PKCS12
#parley.irc.keyStorePassword=@file:/etc/parley/irc.p12.password
```

`IrcMain` runs one server, `parley.irc`, on port 6667 unless `port` says otherwise. TLS is not another server:
it is the server's `secure` setting, with a key store (the framework does not yet refuse to start without
one). How the server is used, and whether more than one runs (each with its own prefix), is for the
application that starts it. It takes the settings of every Parley server, and `password` and `numeric005` of its own. The names are in `META-INF/parley/settings.list`, so a
misspelled `parley.irc.*` name is warned about at start-up.

With parley-launcher, which fetches the jars a program needs (the jar's `META-INF/parley/launcher.list`
is made by `parley-launcher-maven-plugin` as it is built):

```
parley add pirc us.bringardner.parley:parley-irc                                              # the terminal client
parley add ircd us.bringardner.parley:parley-irc us.bringardner.parley.irc.server.IrcMain     # the server
```

`pirc -s host` speaks TLS from the first byte and checks the host name; the certificate must be one
the JVM trusts (`-Djavax.net.ssl.trustStore=...`), and `--no-verify` turns the host name check off.

## Building

`mvn install`. Java 11 or later. Depends on `parley-net`, `parley-iam`, `parley-files`,
`parley-io` and `parley-core`.
