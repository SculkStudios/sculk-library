#!/usr/bin/env bash
# Checks and completes a checkout of repo.sculk.studio around a release (ADR-0062). The release workflow and its
# local rehearsal run the same steps:
#
#   release-repository.sh check  <repository> <version>
#       Before publishing: the version is a release, and no part of it is in the repository yet.
#   ./gradlew publishAllPublicationsToSculkReleaseRepository -Pversion=<version> -Psculk.release.repository=<repository>
#   release-repository.sh verify <repository> <version> <central-bundle.zip> <sbom.json>
#       After publishing: every artifact the Central bundle holds is in the repository byte for byte, every file carries
#       md5, sha1, sha256 and sha512 checksums that match, every maven-metadata.xml lists the version, the plugin
#       markers, BOM, catalog, Maven plugin and sculk-paper-all are present, and the SBOM is added beside them.
set -euo pipefail

fail() {
  echo "release-repository: $*" >&2
  exit 1
}

[ $# -ge 3 ] || fail "usage: $0 check|verify <repository> <version> [bundle.zip sbom.json]"
command=$1
repository=$(cd "$2" && pwd)
version=$3

# A release is immutable and never a snapshot: consumers and Central cache a version forever.
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta|rc)\.[0-9]+)?$ ]] || fail "$version is not a release version such as 6.0.0 or 6.1.0-rc.1."

released_directories() {
  if [ -d "$repository/studio/sculk" ]; then
    find "$repository/studio/sculk" -type d -name "$version"
  fi
}

check() {
  local existing
  existing=$(released_directories)
  [ -z "$existing" ] || fail "$version is already in $repository; releases are immutable:"$'\n'"$existing"
  [ ! -e "$repository/sbom/sculk-studio-$version.cdx.json" ] || fail "the SBOM of $version is already in $repository."
  if [ -d "$repository/studio" ] && [ -n "$(find "$repository/studio" -name '*SNAPSHOT*' -print -quit)" ]; then
    fail "$repository holds a snapshot; this repository serves releases only."
  fi
  echo "release-repository: $repository has no $version yet."
}

digest() {
  case $1 in
    md5) md5sum "$2" ;;
    sha1) sha1sum "$2" ;;
    sha256) sha256sum "$2" ;;
    sha512) sha512sum "$2" ;;
  esac | cut -d' ' -f1
}

# Writes a missing checksum and fails on a wrong one. Gradle writes all four for a file repository; Maven reads md5
# and sha1 and fails a --strict-checksums build without them.
checksums() {
  local file=$1 kind expected actual
  for kind in md5 sha1 sha256 sha512; do
    actual=$(digest "$kind" "$file")
    if [ -f "$file.$kind" ]; then
      expected=$(tr -d ' \r\n' < "$file.$kind")
      [ "$expected" = "$actual" ] || fail "$file.$kind is $expected, but the file's $kind is $actual."
    else
      printf '%s' "$actual" > "$file.$kind"
      echo "release-repository: wrote ${file#"$repository"/}.$kind"
    fi
  done
}

is_checksum() {
  case $1 in *.md5 | *.sha1 | *.sha256 | *.sha512) return 0 ;; *) return 1 ;; esac
}

verify() {
  local bundle=$1 sbom=$2 extracted directory file relative count=0 bytes=0
  [ -f "$bundle" ] || fail "no Central bundle at $bundle."
  [ -f "$sbom" ] || fail "no SBOM at $sbom."
  mapfile -t directories < <(released_directories | sort)
  [ ${#directories[@]} -gt 0 ] || fail "nothing of $version was published into $repository."

  # The repository serves exactly what Central receives: same jars, POMs, module files, SBOMs and signatures.
  extracted=$(mktemp -d)
  trap 'rm -r "$extracted"' RETURN
  python3 -I -m zipfile -e "$bundle" "$extracted"
  while IFS= read -r relative; do
    is_checksum "$relative" && continue
    cmp -s "$extracted/$relative" "$repository/$relative" || fail "$relative differs from the Central bundle, or is missing."
  done < <(cd "$extracted" && find . -type f | sed 's|^\./||')
  for directory in "${directories[@]}"; do
    while IFS= read -r file; do
      relative=${file#"$repository"/}
      is_checksum "$relative" && continue
      [ -f "$extracted/$relative" ] || fail "$relative was published here but is not in the Central bundle."
    done < <(find "$directory" -type f)
  done

  local required=(
    "studio/sculk/sculk-bom/$version/sculk-bom-$version.pom"
    "studio/sculk/sculk-catalog/$version/sculk-catalog-$version.toml"
    "studio/sculk/sculk-paper-all/$version/sculk-paper-all-$version.pom"
    "studio/sculk/sculk-maven-plugin/$version/sculk-maven-plugin-$version.jar"
    "studio/sculk/sculk-gradle-plugin/$version/sculk-gradle-plugin-$version.jar"
    "studio/sculk/studio.sculk.gradle.plugin/$version/studio.sculk.gradle.plugin-$version.pom"
    "studio/sculk/init/studio.sculk.init.gradle.plugin/$version/studio.sculk.init.gradle.plugin-$version.pom"
  )
  for file in "${required[@]}"; do
    [ -f "$repository/$file" ] || fail "$file is missing."
    [ -f "$repository/$file.asc" ] || fail "$file is not signed."
  done

  for directory in "${directories[@]}"; do
    local metadata
    metadata="$(dirname "$directory")/maven-metadata.xml"
    [ -f "$metadata" ] || fail "${metadata#"$repository"/} is missing."
    grep -q "<version>$version</version>" "$metadata" || fail "${metadata#"$repository"/} does not list $version."
    checksums "$metadata"
    while IFS= read -r file; do
      is_checksum "$file" && continue
      checksums "$file"
    done < <(find "$directory" -type f)
  done

  mkdir -p "$repository/sbom"
  cp "$sbom" "$repository/sbom/sculk-studio-$version.cdx.json"
  checksums "$repository/sbom/sculk-studio-$version.cdx.json"

  for directory in "${directories[@]}"; do
    while IFS= read -r file; do
      count=$((count + 1))
      bytes=$((bytes + $(wc -c < "$file")))
    done < <(find "$directory" -type f)
  done
  echo "release-repository: $version is complete in $repository: ${#directories[@]} artifacts, $count files, $bytes bytes."
}

case $command in
  check) check ;;
  verify)
    [ $# -eq 5 ] || fail "usage: $0 verify <repository> <version> <bundle.zip> <sbom.json>"
    verify "$4" "$5"
    ;;
  *) fail "unknown command $command; use check or verify." ;;
esac
