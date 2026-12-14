#!/usr/bin/env bash
# Compares the SHA-256 lists `writeReleaseChecksums` writes (`sha256  path` per line, signatures left out) between two
# builds of one commit, or between a rebuild and what Maven Central serves. The release rehearsal and the release
# workflow run the same steps:
#
#   release-reproducibility.sh compare <expected> <actual> <expected-name> <actual-name>
#       Fails and lists every file that differs, is missing on one side or is not served, with both hashes. Also written
#       to the job summary when GITHUB_STEP_SUMMARY is set.
#   release-reproducibility.sh central <checksums> <output> <version>
#       Downloads every file in <checksums> from Central (CENTRAL_BASE, default https://repo1.maven.org/maven2) and writes
#       the list of what it serves in the same format; a file Central does not serve gets the hash `unavailable`.
set -euo pipefail

fail() {
  echo "release-reproducibility: $*" >&2
  exit 1
}

compare() {
  local expected=$1 actual=$2 expected_name=$3 actual_name=$4
  [ -s "$expected" ] || fail "$expected is missing or empty."
  [ -s "$actual" ] || fail "$actual is missing or empty."

  local differences
  differences=$(awk -v expected_name="$expected_name" -v actual_name="$actual_name" '
    NR == FNR { want[$2] = $1; next }
    { got[$2] = $1 }
    END {
      for (path in want) {
        if (!(path in got)) {
          print path "\tonly in " expected_name "\t" want[path] "\t-"
        } else if (got[path] == "unavailable") {
          print path "\tnot served by " actual_name "\t" want[path] "\t-"
        } else if (got[path] != want[path]) {
          print path "\tdiffers\t" want[path] "\t" got[path]
        }
      }
      for (path in got) {
        if (!(path in want)) print path "\tonly in " actual_name "\t-\t" got[path]
      }
    }
  ' "$expected" "$actual" | LC_ALL=C sort)

  local total
  total=$(grep -c . "$expected")
  if [ -z "$differences" ]; then
    echo "Identical: $total files match between $expected_name and $actual_name."
    return 0
  fi

  local count
  count=$(grep -c . <<< "$differences")
  echo "$count of $total files are not identical between $expected_name and $actual_name:" >&2
  while IFS=$'\t' read -r path kind want got; do
    printf '  %s: %s\n      %s %s\n      %s %s\n' "$kind" "$path" "$expected_name" "$want" "$actual_name" "$got" >&2
  done <<< "$differences"

  echo "::error title=Release is not reproducible::$count of $total files differ between $expected_name and $actual_name; the job log lists them."
  if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
    {
      echo "### $count of $total files differ between $expected_name and $actual_name"
      echo
      echo "| File | Result | $expected_name | $actual_name |"
      echo "| --- | --- | --- | --- |"
      while IFS=$'\t' read -r path kind want got; do
        echo "| \`$path\` | $kind | \`${want:0:16}\` | \`${got:0:16}\` |"
      done <<< "$differences"
    } >> "$GITHUB_STEP_SUMMARY"
  fi
  return 1
}

fetch_one() {
  local path=$1 file hash
  file="$work/$(printf '%s' "$path" | sha256sum | cut -c1-64)"
  if curl -sSf --retry 3 --retry-delay 5 -o "$file" "$base/$path" 2> /dev/null; then
    hash=$(sha256sum "$file" | cut -d' ' -f1)
    rm -f "$file"
    printf '%s  %s\n' "$hash" "$path"
  else
    printf 'unavailable  %s\n' "$path"
  fi
}

central() {
  local checksums=$1 output=$2 version=$3
  [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$ ]] || fail "$version is not a release version such as 6.0.0 or 6.1.0-rc.1."
  [ -s "$checksums" ] || fail "$checksums is missing or empty."
  # Central serves releases only; a snapshot path in the list would be a bug in the rebuild, not a file to look up.
  grep -q "/$version/" "$checksums" || fail "$checksums lists no file of version $version."

  base=${CENTRAL_BASE:-https://repo1.maven.org/maven2}
  work=$(mktemp -d)
  trap 'rm -rf "$work"' EXIT
  export base work
  export -f fetch_one

  awk '{ print $2 }' "$checksums" | xargs -P 8 -I '{}' bash -c 'fetch_one "$1"' _ '{}' | LC_ALL=C sort -k2 > "$output"
  echo "Looked up $(grep -c . "$output") files on $base; $(grep -c '^unavailable ' "$output" || true) are not served."
}

[ $# -ge 1 ] || fail "usage: $0 compare|central ..."
command=$1
shift
case "$command" in
  compare)
    [ $# -eq 4 ] || fail "usage: $0 compare <expected> <actual> <expected-name> <actual-name>"
    compare "$@"
    ;;
  central)
    [ $# -eq 3 ] || fail "usage: $0 central <checksums> <output> <version>"
    central "$@"
    ;;
  *) fail "unknown command $command" ;;
esac
