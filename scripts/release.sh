#!/usr/bin/env bash
set -euo pipefail

die() {
    printf '%s\n' "$*" >&2
    exit 1
}

# Match the versionCode calculation in app/build.gradle.kts without overflowing Int.
version_code() {
    [[ "$1" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || return 1
    awk -F. '
        {
            code = $1 * 10000 + $2 * 100 + $3
            if (code > 2147483647) exit 1
            printf "%.0f\n", code
        }
    ' <<< "$1"
}

[[ $# -ge 1 && $# -le 2 ]] || die "Usage: $0 X.Y.Z [notes-file]"
version=$1
tag="v$version"
new_code=$(version_code "$version") || die "Invalid release version: $version"

notes_file=${2-}
if [[ $# -eq 2 ]]; then
    [[ -f "$notes_file" && -r "$notes_file" ]] || die "Cannot read release notes: $notes_file"
    [[ "$notes_file" = /* ]] || notes_file="$PWD/$notes_file"
fi
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."

# Hold the lock through publication so two runs cannot bump or tag the same tree.
git_dir=$(git rev-parse --absolute-git-dir)
exec {release_lock}<"$git_dir"
flock -n "$release_lock" || die "Another release is in progress"
status=$(git status --porcelain --untracked-files=all)
[[ -z "$status" ]] || die "Release requires a clean git tree"
[[ $(git branch --show-current) == main ]] || die "Release must run on the main branch"
if git show-ref --verify --quiet "refs/tags/$tag"; then
    die "Tag $tag already exists"
fi

current_version=$(sed -n 's/^ferrite\.version=//p' gradle.properties)
current_code=$(version_code "$current_version") || die "Invalid ferrite.version in gradle.properties"
latest=$(printf '%s\n' "$current_version" "$version" | LC_ALL=C sort -su -t. -k1,1n -k2,2n -k3,3n | tail -n 1)
[[ "$latest" == "$version" && "$version" != "$current_version" ]] || die "Version must be greater than $current_version"
(( new_code > current_code )) || die "Version must also increase Android's versionCode"

signing_dir="$HOME/.local/share/ferrite/android"
[[ -f "$signing_dir/release.jks" && -r "$signing_dir/signing.properties" ]] || \
    die "Missing release signing files. Run scripts/make-keystore.sh"
[[ -x ./gradlew ]] || die "Gradle wrapper ./gradlew is missing or not executable"
command -v gh >/dev/null || die "GitHub CLI (gh) is required"

JAVA_HOME="${JAVA_HOME:-$(mise where java@21)}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/android-sdk}"
export JAVA_HOME ANDROID_HOME
build_tools=$(printf '%s\n' "$ANDROID_HOME"/build-tools/*/ | LC_ALL=C sort -V | tail -n 1)
apksigner="${build_tools%/}/apksigner"
[[ -x "$apksigner" ]] || die "apksigner is missing from the newest Android build-tools directory"

gradle_tmp="$HOME/.cache/ferrite-android-tmp"
mkdir -p -- "$gradle_tmp"
export GRADLE_OPTS="${GRADLE_OPTS:+$GRADLE_OPTS }-Djava.io.tmpdir=\"$gradle_tmp\""

abis=(arm64-v8a x86_64)
apks=(dist/ferrite-arm64-v8a.apk dist/ferrite-x86_64.apk)
for apk in "${apks[@]}"; do
    [[ ! -e "$apk" && ! -L "$apk" ]] || die "Refusing to overwrite $apk"
done

scratch=$(mktemp -d "$gradle_tmp/release.XXXXXX")
committed=false
copied_apks=false
cleanup() {
    local result=$?
    if ! $committed && cmp -s -- gradle.properties "$scratch/gradle.properties"; then
        git restore --worktree -- gradle.properties
    fi
    if $copied_apks && { ! $committed || (( result == 0 )); }; then
        # Keep verified APKs for recovery if publishing failed after the commit.
        rm -f -- "${apks[@]}"
    fi
    rm -rf -- "$scratch"
}
trap cleanup EXIT

if [[ -z "$notes_file" ]]; then
    notes_file="$scratch/notes.md"
    if last_tag=$(git describe --tags --abbrev=0 2>/dev/null); then
        git log --format='- %s' "$last_tag..HEAD" > "$notes_file"
    else
        git log --format='- %s' HEAD > "$notes_file"
    fi
fi

sed "s/^ferrite\.version=.*/ferrite.version=$version/" gradle.properties > "$scratch/gradle.properties"
cat "$scratch/gradle.properties" > gradle.properties
./gradlew --no-daemon testDebugUnitTest assembleRelease

mkdir -p -- dist
copied_apks=true
for i in "${!abis[@]}"; do
    cp -- "app/build/outputs/apk/release/app-${abis[i]}-release.apk" "${apks[i]}"
    "$apksigner" verify "${apks[i]}"
done

tracked_status=$(git status --porcelain --untracked-files=no)
[[ "$tracked_status" == ' M gradle.properties' ]] || die "Tracked files changed during the build"
git commit -am "Release $tag"
committed=true
git tag "$tag"
git push origin main --tags
gh release create "$tag" "${apks[@]}" --title "Ferrite $version" --notes-file "$notes_file"
