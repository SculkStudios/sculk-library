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

The three data files keep `format=1` permanently. Later versions may only add fields. Readers ignore
unknown names and preserve their values when rewriting a record. A new verified lease can replace an
unreadable receipt. Never replace an unreadable installation ID or discard unread revocations and refusals.

Publish the first installation ID from a private temporary file without replacing an existing ID.
A concurrent starter reads the winner's ID. Storage need not support file locks. Each write uses a
unique temporary file in the destination folder. Retry brief sharing conflicts for less than half a
second. A first start needs somewhere to save the installation ID. Once a lease verifies, a failed
save only warrants a warning. The next renewal tries again.

Check ownership immediately before moving or deleting a file. A removal for the ID in `license.install`
retires that ID even if a partial restore left another installation's receipt beside it. Keep the
unrelated receipt. Ignore a late removal when the installation file names a different ID.

A verified download refusal allows one switch to a different configured key within the same deadline.
A removal ends renewal. At startup only, if the download key gets a removal and a verified receipt belongs
to the configured key, ask that key about the same installation. Keep unrelated receipts on refusal.
If both keys were refused, record both references before removing their receipt so an interrupted deletion
cannot restore it. If the replacement gets no answer, an otherwise valid saved lease can cover startup.

Show the fields sent before the first check. Save that fact and hashes of displayed notices with the local
state. Only verified messages supply owner guidance. Strip formatting and controls, keep links and local
paths out of Doctor, and use a separate support line with short references. A response header can supply
a UUID for support but never a licence decision. Each failed host gets one explanation per outage.
Optional help links use a local code fragment and add no network requests. Validate the type of every
notice and refusal message. Display up to three notices and shorten each message to 200 UTF-16 units
without ending on a high surrogate. Keep all decision fields and the 16 KiB envelope limit strict.

Allow up to three rounds within 15 seconds, with nominal start times of 0, 3 and 10 seconds. Vary
each pause by up to 20% to spread retries after an outage. A usable saved lease skips the third
round. Leave time for a reply after a cached name failure clears. Apply each endpoint's `Retry-After`
from the time of its response. Skip that endpoint if its wait would exhaust the budget.

## Consequences

An ownership check and a file move or deletion are separate operations. If two servers change the
same folder between them, the last writer can leave a stale receipt or remove a newer file. An
offline restart can then fail. On the next connected start the client uses the current installation
ID, recovers a missing ID from a verified receipt when possible, or requests a new place if both
are lost. That last case can consume another place. A successful answer restores matching files.
Give each server its own data folder.

Plugins can share support references and outage behaviour across platforms. The client depends on platform
interfaces and the configuration reader. It adds no server SDK. Tests can sign replies using ephemeral keys
in `sculk-testkit`. Plugins remain responsible for distributing their public release settings, protecting
customer configuration and returning from startup when opening the licence fails.
