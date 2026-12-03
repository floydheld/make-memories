#!/usr/bin/env bash
# Releases of Make Memories, as GitHub releases with the APK (for Obtainium, and IzzyOnDroid, which takes them from there).
#
#   ./release.sh prepare 1.1        raises versionCode, sets versionName to 1.1, commits that and tags it v1.1; a version with a suffix,
#                                   like 1.1-beta1, becomes a prerelease (Obtainium skips those unless told to include them)
#   (then the release APK is built from the tagged tree, by the host: request android-install@makememories)
#   ./release.sh publish [NOTES]    pushes main and the tag and makes the GitHub release with that APK, once it is checked to be that
#                                   version and signed with the app's key; NOTES is a file, else the commits since the last release
set -euo pipefail
cd "$(dirname "$0")"

gradle=app/build.gradle.kts
apk=app/build/outputs/apk/release/app-release.apk
die() { echo "release: $*" >&2; exit 1; }
clean() { git diff --quiet && git diff --cached --quiet || die "there are uncommitted changes"; }
tool() { ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/"$1" 2>/dev/null | sort -V | tail -1; }

case "${1:-}" in
prepare)
    version="${2:-}"
    [[ "$version" =~ ^[0-9]+(\.[0-9]+)*(-[a-z]+[0-9]*)?$ ]] || die "usage: ./release.sh prepare 1.1 (or 1.1-beta1 for a prerelease)"
    clean
    [ "$(git branch --show-current)" = main ] || die "not on main"
    git rev-parse -q --verify "refs/tags/v$version" >/dev/null && die "v$version exists already"
    code=$(sed -n 's/^ *versionCode = \([0-9]*\)$/\1/p' "$gradle")
    [ -n "$code" ] || die "no versionCode in $gradle"
    # the first release keeps the versionCode it has
    git describe --tags --abbrev=0 >/dev/null 2>&1 && code=$((code + 1))
    sed -i "s/^\( *versionCode = \)[0-9]*$/\1$code/; s/^\( *versionName = \)\".*\"$/\1\"$version\"/" "$gradle"
    git diff --quiet "$gradle" || git commit -q -m "Version $version" "$gradle"
    git tag -a "v$version" -m "Version $version"
    echo "Tagged v$version (versionCode $code). Now build the release APK on the host, then: ./release.sh publish"
    ;;
publish)
    tag=$(git describe --tags --exact-match HEAD 2>/dev/null) || die "HEAD is not a release tag: ./release.sh prepare first"
    version="${tag#v}"
    clean
    [ -f "$apk" ] || die "no $apk: build it on the host first"
    [ "$(stat -c %Y "$apk")" -ge "$(git log -1 --format=%ct "$tag")" ] || die "$apk is older than $tag: build it again"
    badging=$("$(tool aapt2)" dump badging "$apk" | sed -n 1p)
    [[ "$badging" == *"versionName='$version'"* ]] || die "$apk is not version $version: $badging"
    # signed with the app's key, not a debug key or none: its certificate's fingerprint is in release-key.sha256 (public, the key isn't here)
    [ -s release-key.sha256 ] || die "release-key.sha256 is missing: the SHA-256 fingerprint of the app's key"
    want=$(tr -d ': \n' < release-key.sha256 | tr 'A-F' 'a-f')
    have=$("$(tool apksigner)" verify --print-certs "$apk" | sed -n 's/.*certificate SHA-256 digest: //p' | sed -n 1p)
    [ "$want" = "$have" ] || die "$apk is not signed with the app's key (release-key.sha256)"
    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT
    notes=$tmp/notes.md
    if [ -n "${2:-}" ]; then cp "$2" "$notes"
    else
        last=$(git describe --tags --abbrev=0 "$tag^" 2>/dev/null || true)
        git log --format='- %s' ${last:+"$last.."}"$tag" | grep -v '^- Version [0-9.]*\(-[a-z]*[0-9]*\)\?$' > "$notes" || true
    fi
    out=$tmp/MakeMemories-$version.apk
    cp "$apk" "$out"
    git push -q origin main "$tag"
    pre=()
    [[ "$version" == *-* ]] && pre=(--prerelease)
    gh release create "$tag" "$out" --title "Make Memories $version" --notes-file "$notes" "${pre[@]}"
    ;;
*)
    sed -n '2,9p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
