#!/usr/bin/env bash
set -euo pipefail
umask 077

signing_dir="$HOME/.local/share/ferrite/android"
keystore="$signing_dir/release.jks"
properties="$signing_dir/signing.properties"
secret_attributes=(service ferrite-android user signing)

die() {
    printf '%s\n' "$*" >&2
    exit 1
}

mkdir -p -- "$signing_dir"
# Keep concurrent runs from replacing the password for an existing key.
exec {signing_lock}<"$signing_dir"
flock -x "$signing_lock"

if [[ -e "$keystore" || -L "$keystore" ]]; then
    [[ ! -e "$properties" ]] || die "Refusing to overwrite $keystore"
    password=$(secret-tool lookup "${secret_attributes[@]}") || die "No signing password found for $keystore"
    [[ -n "$password" ]] || die "The signing password is empty"
    FERRITE_SIGNING_PASSWORD="$password" keytool -list -keystore "$keystore" -alias ferrite \
        -storepass:env FERRITE_SIGNING_PASSWORD >/dev/null
else
    password=$(od -An -N16 -tx1 /dev/urandom | tr -d '[:space:]')
    [[ ${#password} -eq 32 ]] || die "Couldn't generate a signing password"
fi

staging=$(mktemp -d "$signing_dir/.signing.XXXXXX")
trap 'rm -rf -- "$staging"' EXIT

if [[ ! -e "$keystore" && ! -L "$keystore" ]]; then
    FERRITE_SIGNING_PASSWORD="$password" keytool -genkeypair -noprompt \
        -keystore "$staging/release.jks" -storetype JKS -alias ferrite \
        -keyalg RSA -keysize 4096 -validity 36500 -dname 'CN=Ferrite' \
        -storepass:env FERRITE_SIGNING_PASSWORD -keypass:env FERRITE_SIGNING_PASSWORD
    printf '%s' "$password" | secret-tool store --label="Ferrite Android signing" "${secret_attributes[@]}"
    mv -T -- "$staging/release.jks" "$keystore"
fi

printf 'storeFile=%s\nstorePassword=%s\nkeyAlias=ferrite\nkeyPassword=%s\n' \
    "${keystore//\\/\\\\}" "${password//\\/\\\\}" "${password//\\/\\\\}" > "$staging/signing.properties"
chmod 600 -- "$staging/signing.properties"
mv -T -- "$staging/signing.properties" "$properties"

printf 'Signing configuration written to %s\n' "$properties"
printf '\nBACK UP %s AND ITS PASSWORD NOW.\n' "$keystore" >&2
printf 'Without this signing key, installed Ferrite apps cannot update.\n' >&2
