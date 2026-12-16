#!/usr/bin/env bash
# Runs ./gradlew with $GRADLE_ARGUMENTS, and once more when every failure Gradle reports is a network failure.
set -uo pipefail

# Only Gradle's own failure report is read: server consoles stream into the same output and print
# "Connection reset" and the like in passing tests.
network='Could not (GET|HEAD|get resource|download|resolve host)|Could not find [^ ]+:[^ ]+:|'\
'Received status code (408|429|5[0-9][0-9])|response code: (408|429|5[0-9][0-9])|status code: (404|408|429|5[0-9][0-9])|'\
'FileNotFoundException: https?:|404 Not Found|Connection (reset|refused)|[Cc]onnect timed out|Read timed out|'\
'Remote host terminated the handshake|UnknownHostException|SocketTimeoutException|SSLHandshakeException|Premature EOF|'\
'could not resolve plugin artifact|Dependency verification failed'
# A verification failure is among them because a signature that could not be downloaded is reported as one. The second run
# verifies everything again, so an artifact that is really wrong fails both.
genuine="There were failing tests|Integration scenarios failed|Execution failed for task '[^']*:verify"

set -f
# shellcheck disable=SC2206 # task paths and flags never contain spaces or glob characters
arguments=($GRADLE_ARGUMENTS)
set +f

log="$(mktemp)"

gradle() {
  ./gradlew "${arguments[@]}" "$@" 2>&1 | tee "$log"
  return "${PIPESTATUS[0]}"
}

# Succeeds when the report holds at least one failure and each one is a network failure and nothing else.
only_network_failures() {
  awk -v network="$network" -v genuine="$genuine" '
    /^\* What went wrong:/ { failures++; inside = 1; next }
    /^\* (Try|Exception is|Get more help):/ || /^BUILD FAILED/ { inside = 0 }
    inside && $0 ~ network { net[failures] = 1 }
    inside && $0 ~ genuine { real[failures] = 1 }
    END {
      if (failures == 0) exit 1
      for (i = 1; i <= failures; i++) if (!net[i] || real[i]) exit 1
    }
  ' "$log"
}

gradle
status=$?
if [ "$status" -ne 0 ] && only_network_failures; then
  # Central answers a burst with 429s for a while; an immediate retry meets the same limit.
  echo "::warning title=Gradle retried::Every failure was a download or resolution failure; running Gradle once more in 90 s."
  sleep 90
  # Gradle remembers for a day that a signature was not there, so only a refresh asks for it again.
  if grep -q 'Dependency verification failed' "$log"; then gradle --refresh-dependencies; else gradle; fi
  status=$?
fi
rm -f "$log"
exit "$status"
