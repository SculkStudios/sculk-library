# ADR-0065: A licence client for paid plugins

**Status**: Proposed · **Date**: 2026-12-16

## Context

A paid plugin may need an online licence check at startup. If each plugin supplies its own transport,
file handling and renewal loop, the same outage can leave one plugin running and another unable to restart.
A synchronous check also holds up the server thread while it waits for the network.

## Decision

Offer a neutral, experimental `sculk-licensing` module. A plugin supplies its release settings, key sources
and startup failure policy. It opens one scope-owned handle. All providers return unverified bytes and the
same verifier checks them. The transport uses the JDK HTTPS client. Key resolution reads existing files
before the plugin loads its typed configuration.

Only opening the handle makes a startup decision. A verified refusal is remembered for the key that received it.
An unavailable service or an unusable reply allows a valid local lease. The release sets a date after which
startup can continue without a reply in the absence of a stored refusal. Renewal, an owner's recheck and
deactivation share one queue. Doctor presents diagnostics and the client never disables a running plugin.

Store the exact signed reply and its local receipt together by atomic replacement. Commit that file before
clearing a previous refusal. Record a refusal before retiring the old lease. The last answer time and lease
reference let a restart recognise a completed replacement after a crash. Each fresh online lease starts a
new local clock record. Offline starts can only raise it.

A verified download refusal allows one switch to a different configured key within the same deadline.
An installation removal remains terminal. Keep an unrelated receipt when recording a refusal.
If both keys were refused, record both references before removing their receipt so an interrupted deletion
cannot restore it. If the replacement gets no answer, an otherwise valid saved lease can cover startup.

Show the fields sent before the first check. Save that fact and hashes of displayed notices with the local
state. Only verified messages supply owner guidance. Strip formatting and controls, keep links and local
paths out of Doctor, and use a separate support line with short references. A response header can supply
a UUID for support but never a licence decision. Each failed host gets one explanation per outage.
Optional help links use a local code fragment and add no network requests.

## Consequences

Plugins can share support references and outage behaviour across platforms. The client depends on platform
interfaces and the configuration reader. It adds no server SDK. Tests can sign replies using ephemeral keys
in `sculk-testkit`. Plugins remain responsible for distributing their public release settings, protecting
customer configuration and returning from startup when opening the licence fails.
