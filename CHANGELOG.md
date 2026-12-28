# Changelog

## parley-irc 2.0.0 (unreleased)

### Changed (2026-12-28: links are records only)

- `links` is one record for each server (`name=irc2.example,host=10.0.0.2;name=...`). The list of names with
  `link.<name>.host`, `port`, `secure`, `password` and `autoConnect` is gone; a server configured that way does not start.

### Changed (2026-12-22: Require TLS is honored)

- Tests call `loadSettings` before they start a server that is given settings.
- **With `requireTls` on, no password is taken on a connection that isn't using TLS:** `OPER` (491), `SERVICE` (492), a server linking in (`ERROR`) and the server's own password (464). It is the setting of the port the client came in on. Clients that log in to nothing register as before. Needs the parley-net that has `IProcessor.isRequireTls()`.

### Changed (2026-12-16: an installed server starts without anyone preparing the host)

- The `dataStore` setting is described for `IrcServer` by `AbstractNetServer`, like for every server, so an application can show and set it. The data store is still required.
- A node needs no `node.properties`: a folder without one is a node with the defaults. A node with no `name` is called `irc.localhost` (`IrcNode.DEFAULT_NAME`), and the log warns that it is using it.
- A server with no user registry starts, with no operators: OPER is refused with 491, and the log says how to set `authenticationProvider`. It used to refuse to start.

### Added (2026-12-16: the links as records)

- The `links` setting is described as a list of records (parley-core `SettingType.RECORDS`), one for each server this one may dial, with the fields `name`, `host`, `port`, `secure`, `password` and `autoConnect`: `name=irc2.example,host=10.0.0.2,port=6697,secure=true,password=@env:LINK,autoConnect=true;name=irc3.example,host=h3`. They are the settings `link.<name>.host`, `.port`, `.secure`, `.password` and `.autoConnect` in one value. The older form, a list of names with the `link.<name>.*` settings, is still read (a value with `=` is the new form). The server refuses a name that is not a server name, a missing host and a password that is not a reference.

### Added (2026-12-16: IrcServer describes its settings)

- `IrcServer.getSettingDescriptors()` describes `password` (a reference to where the PASS password is kept), `numeric005`, `links`, `linkRetry`, `linkRetryMax` and `linkCompression` with the settings every Parley server has, so an application that asks a server for its settings (parley-server-admin) shows them, with a label, a description, a default and the allowed values. The server checks them: a password that is not a reference, a link name that is not a server name, a number that is not one. A value an application gives (`applySettings`) wins over the properties; the properties still work as before. The settings of each link are described with the links (see above).

### Changed

- **Links to ngIRCd** (decision D116, found by `NgircdInteropTest` against ngircd 26.1): a registering `SERVER` is accepted as
  `name hop token info` (RFC 2813), `name hop info` (RFC 1459) or `name info` (ngIRCd's own); this server now sends
  `SERVER name hop info`, because ngIRCd answers RFC 2813's form with 461. A server's `NICK` that introduces a user has
  the user's server as its prefix, which ngIRCd requires (`ERROR :Prefix missing` otherwise). Link compression, with the
  Z option, is confirmed against ngIRCd in both directions. `NgircdInteropTest` links to a real ngircd and is skipped when
  it is not installed; it also covers a link over TLS both ways (with an untrusted certificate refused) and a second ngircd
  linked behind the first (decision D117). Those needed no change to the server.
- Flood control (RFC 2812 section 5.8) is parley-net's input throttle (`setInputThrottle`) instead of the session's own
  timer and queue (decision D112). The `floodPenalty` and `floodLimit` settings and their behaviour are as they were; a
  connection a server link comes over is let go when it registers. Needs parley-net's `input-throttle` branch.
- The node's folder, `node.properties` and the MOTD are now rooted at the server's DataStore
  (decision D45): the `parley.irc.node` setting is gone; the node's folder is the `dataStore`
  setting (or `setDataStore`). The `motd` setting is a path inside the DataStore or a `filesource:`
  URL. A wrong PASS goes through the framework's `refuseLogin` (delay, ban, close) before 464.
  `IrcNode.getVersion()` reports the version from `BuildInfo`.

### Added

- **Stage 5, `node.properties` is read by the framework** (decisions D100, D106): `IrcNode.open` reads the file with core's
  `BaseObject.readSettingsFile`, as every Parley settings file is read. A `parley.include=other.properties` line brings in another
  file (the settings after it win; the name may have `${name}` variables), a missing include or a variable without a value stops
  the node with an error that names the file, the warning for an unknown setting names the file it is in, and a file that isn't
  UTF-8 is read as ISO-8859-1 and a byte-order mark is ignored. Values are not changed: `${` in a value stays as written.
- **Stage 5, link retries back off** (decisions D100, D105): an automatic dial that fails, or a link that ends before the server
  answers (a refused password, say), is tried again after `linkRetry` seconds, then twice that, and so on up to the new setting
  `<prefix>.linkRetryMax` (default 600 seconds); a link that comes up ends it. Each server it may dial has its own parley-net
  `UpstreamHealth`. Before, every retry waited `linkRetry`, for ever, so a refused link wrote a log line every 30 seconds.
- **Stage 5, the split delays use core's `ExpiringCache`** (decisions D100, D103): the nickname delay and the channel delay (with the
  safe-channel look-ahead) were two maps that dropped an entry only when it was asked for, so a name nobody asked for again stayed
  for good. They are now two `ExpiringCache` instances, each at most `reservationLimit` entries (new node setting, default 10000;
  when full the entry used least recently is dropped, which ends that delay early). The delays and the RFC rules are the same.
  `nickDelay`, `channelDelay`, `safeChannelLookAhead` and `reopDelay` were missing from the node's known settings, so a settings
  file that held them logged them as unknown; they are known now.
- **Stage 5, link compression uses the framework** (decisions D100, D101): `LinkCompression` is gone. A compressed link calls
  `INioConnection.startCompression(Compression.DEFLATE)` (parley-net, with parley-io's `Compression`), which orders the
  compressed writes, inflates the input within the connection's input buffer, and frees the compressor when the link closes.
  What goes on the wire is the same (one zlib stream each way, started after the SERVER of the server that answers). Needs the
  parley-io and parley-net branches `compression-io` and `compression-net`.

- **Stage 4, MODE parameters** (decision D99): a channel MODE that needs its parameter (+k, +l, +o, +v, -o, -v) without it answers 461
  (RFC 1459 section 4.2.3.1, RFC 2812 section 3.2.3); it used to be ignored.

- **Stage 4, RFC 1459 audit** (decision D97): SUMMON and USERS answer 445 and 446 (disabled, as RFC 2812 sections 4.5 and 4.6 allow;
  411 for SUMMON with no user, 402 for another server). TRACE (RFC 2812 section 3.4.8, RFC 1459 section 4.3.6): the links as 206, the
  local users as 205 and 204 for an operator only, ended by 262; a user or a server of another server gets the next link (200); 402 for
  an unknown target.
  REHASH, DIE and RESTART (RFC 2812 sections 4.1 to 4.3; decision D98) are for operators only (481 for anyone else). REHASH answers 382
  and reads the MOTD again. The server never stops itself: `IrcServer.setRehashHook`, `setDieHook` and `setRestartHook` give the host
  a callback (run on its own thread, passed the operator's nickname); with no die or restart hook the command is unknown (421). The other
  users with mode w are told by WALLOPS.

- **Stage 3, link compression and the P option** (RFC 2813 sections 4.1.1, 5.3.1.1 and 5.3.1.2; decision D96): `<prefix>.linkCompression`
  (default false) makes the server ask for Z in PASS, to answer it when the other server asks, and to compress the link when both
  want it: one zlib stream each way, started after the SERVER of the server that answers, each message flushed (SYNC_FLUSH). Input
  that inflates to more than 64 KB without the end of a message, or isn't zlib, closes the link. The server sends P when it has the
  nickname delay and flood control on, and refuses a server whose PASS has P if it hasn't (RFC: such a server requires them of
  every server it links to). Tested between two servers, and the decoder alone; not against another implementation.
- **Stage 3, safe channels and splits** (RFC 2811 sections 3.2, 5.2.2, 5.2.3 and 5.2.4; decision D95): with a channel delay, a safe
  channel that loses a member to a split (an operator or not) can't be made again with `!!shortname` for the longer of the
  delay and `safeChannelLookAhead` (seconds, default 3 days; it is only used with a channel delay); 437 for the user. A safe
  channel that is still there can be joined as before, and its short name can't be used beside it.
- **Stage 3, CONNECT and SQUIT for other servers** (RFC 2812 sections 3.4.7 and 3.1.8; decision D94): an operator's
  `CONNECT target port remote` is sent to the first server whose name matches `remote` (402 when none does), which makes the attempt
  (only for a link it has configured), tells the users that want WALLOPS who asked, and answers the operator with NOTICEs. An
  operator's `SQUIT server comment` for a server that isn't a direct link is sent on to that server, which says why in a WALLOPS and
  breaks its link toward the operator; the servers between are not touched. A server only believes these from a user with mode `o`.
  A NOTICE or PRIVMSG from a server to a user is delivered.
- **Stage 3, services across links** (RFC 2813 sections 4.1.4 and 5.3.2; decision D93): a service is told to the other servers with
  `SERVICE name token distribution type hopcount :info` (in the burst after the users, and when it registers), kept from servers
  its distribution mask doesn't match, passed on only to servers it matches, and removed by QUIT or when its link goes. SERVLIST
  shows the server and hop count of a service of another server; SQUERY reaches a service of another server (`name` or
  `name@server`, 402 for a server that isn't known, 408 when the service isn't on it) and a user of another server can SQUERY a service here.
- **Stage 3 step (e), scripted interop** (decision D91): `Stage3InteropTest` has a scripted peer that speaks RFC 2813 the way ngIRCd
  does (version `0210-IRC+` with a flag list, a server behind the peer, users, then channels with NJOIN, PING, ERROR). It proves the
  RFC text, not ngIRCd itself.
- **Stage 3 step (e), TLS on links** (RFC 2813 7.2; decision D90): a link dialed with `link.<name>.secure=true` is TLS from the first byte
  (RFC 7194) and the other server's certificate is checked against the trust managers (the JVM default, or
  `SecureBaseObject.setDefaultTrustManagers`) and the host name; a link to an untrusted certificate is not made. A server that
  takes TLS takes links over it on the same port, as it takes users. Tested with two servers. Not done: interop tests against
  ngIRCd (it can't be installed in the cloud workspace).
- **Stage 3 step (d), dialing other servers** (RFC 2813 5.3, RFC 2812 3.4.4, 3.4.5, 3.4.7, 3.7.3; decision D76 and D89):
  the servers this one may dial are settings of the IRC server (`<prefix>.links`, then `<prefix>.link.<name>.host`, `port`, `secure`,
  `password` (a credential reference), `autoConnect`, and `<prefix>.linkRetry`). `CONNECT <name>` (operators) dials one on parley-net's
  `NioClient`; the session sends PASS and SERVER first, and the link registers when the server answers with its own; with
  `autoConnect` the server is dialed at start and again after the link ends. `SQUIT <server> <comment>` (operators) breaks the
  link to a server that is linked here; `LINKS [mask]` lists the servers; `STATS l` lists each link with its traffic.
  Not built: TLS certificate checks beyond NioClient's, compression.
- **Stage 3 step (c), recovering from a split** (RFC 2811 3.1, 4.2.7, 5.1, 5.2.5; RFC 2813 5.6, 5.7; decisions D85 to
  D87): three settings, all in seconds and off at 0: `nickDelay` keeps the nickname of a user lost to a split or
  killed (local users get 433 until it is over, or until the user comes back); `channelDelay` keeps a `#` channel that
  lost an operator to a split and is left empty, so local users get 437 on JOIN until a user of another server joins
  or the delay is over; `reopDelay` gives mode `r` (new, `!` channels only, set and cleared by the creator) its
  effect: a channel that has had no operator for that long, plus a random wait, gets its members opped (five or
  fewer) or the one with the least nickname. The check runs when a connection is idle, as the node has no timer.
  A KILL, KICK or MODE from a link that names a nickname that has just changed finds the user through the WHOWAS
  history. Not built: the safe-channel delay and the look-ahead of channel IDs (RFC 2811 5.2.2 and 5.2.3).
- **Stage 3 step (b2), channels across links** (RFC 2813 sections 4.2, 4.3 and 5.3.2; decisions D82 to D84): the users
  of other servers are members of the channels. After the users, a new link gets `NJOIN` for every channel but the
  `&` ones (`@@` for the creator, `@` for operators, `+` for voice) and `MODE` for its modes and its ban, exception
  and invitation lists; topics are not sent, as the RFC has none. What a user of this server does on a channel
  (JOIN, PART, KICK, MODE, TOPIC, PRIVMSG, NOTICE) goes to the other servers with the nickname as prefix; a JOIN that
  makes a channel carries `^Go` (`^GO` on a safe channel), messages go only to the servers that have members, the rest
  to every server. A link's JOIN, NJOIN, PART, KICK, MODE, TOPIC, PRIVMSG, NOTICE and INVITE are applied here, told to the
  local members and passed to the other links. A QUIT, KILL, collision or split takes a user off its channels and the
  local members get its QUIT.
- **Stage 3 step (b1), users of other servers** (RFC 2813 sections 3.3, 4.1.3, 5.3.2 and 6.2.1; decisions D75 and
  D80): `RemoteUser` is an `IrcUser` on another server. The server form of `NICK` introduces one, `:old NICK new`
  renames it, and `QUIT`, `KILL`, `MODE` and `WALLOPS` from a link are applied and passed on; `PRIVMSG` and `NOTICE`
  to a user are delivered here or sent toward the user's server. The burst after the servers lists the users, and
  the local users are announced and their nickname changes and quits passed to every link. The same nickname on two
  servers kills both users (no timestamps); a message from a user that belongs to another link is a KILL for it.
  A split removes the users behind it. `WHOIS`, `WHO` and `LUSERS` show the user's server. Channels come with
  step (b2).
- **Stage 3 step (a), server links** (RFC 2813 sections 4.1 and 5.3, RFC 2810; decisions D72 to D76): a
  connection that sends PASS (with its version and flags) and then SERVER is a link to another server, on the
  same port as users. The peer logs in as the principal named by the server name, with the PASS password, and
  needs the `irc.link` permission in the user registry (a wrong password counts as a failed login). This
  server answers with its own PASS and SERVER, then the servers it knows. The node keeps a table of the servers
  of the network (`RemoteServer`, `IrcNode.findServer`/`getServers`): `SERVER` from a link adds a server behind
  it and tells the other links, `SQUIT` takes one and what is behind it away, a server that is known already
  closes the connection it came on, and a closed link is announced to the other links with a SQUIT for each
  server behind it. Users and channels of other servers come with step (b). `LUSERS` counts the servers.
- **Stage 2 step (d), the modes `a` and `q`** (RFC 2811 sections 4.2.1 and 4.2.5; decisions D69 to D71): on an
  anonymous channel (`&` and `!` only; `&` operators toggle it, only a `!` channel's creator sets it and it stays)
  everything members send, JOIN, PART, KICK, TOPIC and MODE included, comes from `anonymous!anonymous@anonymous.`
  for the others; NAMES, WHO and WHOIS show nobody else; a QUIT is a masked PART; a nickname change is not told
  to it; the nickname `anonymous` is refused (432). `q` is set by a server only (users get 472): a quiet
  channel's joins, parts, kicks and nickname changes are not told to the others, and NAMES and WHO show only the
  user. 005: `CHANMODES=beI,k,l,aimnpqst`.
- **Stage 2 step (c), `!` safe channels** (RFC 2811 sections 3.2, 4.1.1 and 5.2; decisions D65 to D67):
  `JOIN !!short` makes a safe channel named `!` + a five-character ID + the short name. The ID is the Unix
  time in seconds modulo 36^5 in the RFC's base (`ChannelIds`). A short name that any safe channel has is refused
  with 437 "Channel name is already in use". `JOIN !IDshort` joins an existing safe channel, and 403 if there is
  none. The first member is the channel creator and an operator; `MODE !chan O` answers 325, and setting or
  clearing `O` is refused with 482. `CHANTYPES=#&+!`.
- **Stage 2 step (b), `+` channels** (RFC 2811 sections 2.3 and 2.4.1; decision D64): a `+` channel has no channel
  operators (nobody gets `@`, not even the first member) and supports no modes: every MODE change or list
  query answers 477, and its mode is always `+t`. As `t` is set but nobody is an operator, any member
  may change its topic (the RFC doesn't say who). `CHANTYPES` in 005 is `#&+`.
- **Stage 2 step (a), the `e` and `I` lists** (RFC 2811 4.3.1 and 4.3.2; decisions D61 and D62): a channel's
  exception masks let a user past a ban (joining and speaking), and its invitation masks let a user into
  an invite-only channel. `MODE #chan e` and `MODE #chan I` list them (348/349 and 346/347), they are
  set and removed by channel operators like bans, and 005 says `CHANMODES=beI,k,l,imnpst`. A full list
  (100 masks) answers 478 (`ERR_BANLISTFULL`) for the mask that doesn't fit, for all three lists (D63).
- **The protocol package** (`us.bringardner.parley.irc.protocol`), shared by the server, its
  server links and the client: `IrcMessage` and `Prefix` (RFC 2812 section 2.3.1), `Numeric`
  (every RFC 2812 reply, which includes RFC 1459's, and `RPL_ISUPPORT`), `IrcMessage.newDecoder()`
  (parley-net's `LineFrameDecoder`: CR LF, CR or LF; 512-byte limit), messages read as UTF-8 or
  ISO-8859-1 (parley-io's `IoUtils.decodeUtf8OrLatin1`), `CaseMapping`, `Masks` (RFC 2812
  section 2.5, on parley-core's `Wildcards`) and `IrcSyntax` (nicknames, channel names, users,
  keys).
- **The server, stage 1 step (a)** (`us.bringardner.parley.irc.server`): `IrcNode` (the RFC's
  server: name, users; a folder of its own holding `node.properties`, shared by the servers
  that have the same DataStore; names it doesn't know are logged as warnings and listed by
  `getUnknownSettings()`), `IrcServer`
  (a server on parley-net's `NioServer`, default port 6667), `ClientSession` and `IrcUser`.
  Registration with PASS (optional server password, given only as a reference: `@keychain:`,
  `@file:` or `@env:`; a plain value stops the server from starting), NICK and
  USER (RFC 2812's mode bitmask and RFC 1459's form), QUIT, PING and PONG; the welcome 001-004,
  005 as `RPL_ISUPPORT` or kept for `RPL_BOUNCE` (`numeric005`), LUSERS and MOTD; user modes
  (`aiwroOs`); 421 for unknown commands and CAP; flood control (RFC 2812 section 5.8);
  registration and ping timeouts; a client with too much unsent output is dropped.
- **The server, stage 1 step (b)**: channels (`IrcChannel`, `#` and `&`, modes `biklmnopstv`)
  with JOIN, PART, MODE for channels, TOPIC, NAMES, LIST, INVITE and KICK, and PRIVMSG and NOTICE
  to channels and users (RFC 2812 sections 3.2 and 3.3). A user's NICK and QUIT go to everyone on
  their channels. The node's `maxChannels` setting (default 10, sent as `CHANLIMIT`); 005 also
  sends `MODES=3`. A closed link frees its nickname at once.
- **The server, stage 1 step (c), queries** (`QueryCommands`, decision D47): AWAY (user mode `a`;
  a PRIVMSG to an away user gets RPL_AWAY), ISON, USERHOST, WHO (channel, mask, `o`; invisible
  users only to those who share a channel), WHOIS (with the idle time and sign-on time; secret and
  private channels only to members), WHOWAS (the node's `whowasSize` setting, default 100),
  VERSION (followed by 005 when the server sends RPL_ISUPPORT), TIME, ADMIN (`adminLocation1`,
  `adminLocation2`, `adminEmail`; 423 when none is set), INFO, STATS (`l`, `m`, `o`, `u`) and
  WALLOPS (operators only, to users with mode `w`).
- **The server, stage 1 step (c), operators** (`OperatorCommands`, decision D48): OPER logs in
  against the user registry of the server the client is connected to (a `PasswordCredential`), and
  a user who holds the standard `admin` permission becomes an operator (user mode o); a wrong name
  or password is 464, counted by the framework like any failed login (the delay, the ban and the
  limit on attempts), and a right one without the permission is 491. KILL (operators only) sends
  the user KILL and ERROR, closes the link and tells their channels QUIT with `Killed (op (comment))`.
  **An IrcServer now needs a user registry** (`authenticationProvider`, or `setUserRegistry`): without
  one it doesn't start, and says why.
- **The server, stage 1 step (c), services and masks** (`ServiceCommands`, decisions D49 to D51):
  SERVICE registers a service: the nickname is the login name and the PASS before it the password,
  checked as OPER's are (the user registry and the `admin` permission; 464 for a wrong login, 492
  without the permission). A service is in the nickname space but isn't counted or listed as a user
  (LUSERS counts it as a service) and may not join channels (484). SQUERY sends text to a service
  (`name` or `name@server`; 408 when there is none), SERVLIST lists services by name mask and type.
  Operators may send PRIVMSG and NOTICE to `$servermask` and `#hostmask` targets (481 for others, 413
  and 414 for a mask without a top level domain or with a wildcard in it); a `#` target is a host
  mask only for an operator when it has a '.' and no channel has the name.
- **The client, stage 1 step (d)** (`IrcClient`, `IrcListener`, `Pirc`; decisions D52 and D53): a
  client library on `NioClient` with event callbacks, PING answers, nickname fallback while
  registering, and the channels, topics and members it is on; TLS from the first byte with a host
  name check (`setSecure`, `setVerifyHostname`). `pirc` is a line oriented terminal client on it.
- **The service, TLS and the settings list, stage 1 step (e)** (`IrcMain`; decisions D54 to D56):
  `IrcMain` runs the server through `ServerMain.run`: the server (`parley.irc`). `META-INF/parley/settings.list` names the settings the module reads. The port setting
  is now read when the server starts, so a settings file can give it (it was read when the server
  was made, before the file). `IrcClient.quit` waits for the server to close the link, so the
  server sees the QUIT text and not a dropped connection. The client's TLS is tested against a server
  with a certificate: a trusted one, a host name that doesn't match, an untrusted one, and a plain
  client on the secure port.
- **Run with parley-launcher**: `parley-launcher-maven-plugin` writes `META-INF/parley/launcher.list`
  into the jar, with `Pirc` as its main class, so `parley add pirc us.bringardner.parley:parley-irc`
  works, and `parley add ircd us.bringardner.parley:parley-irc us.bringardner.parley.irc.server.IrcMain`
  adds the server. (Decision D57.)
- **One server (D60)**: `IrcMain` runs one server, `parley.irc`; TLS is its `secure` setting, not a second
  server (`parley.ircs` and its 6697 default are gone). It decides nothing from System properties, and the
  server reads no setting before `prepareToStart`. How the server is used is for the application that starts it.
