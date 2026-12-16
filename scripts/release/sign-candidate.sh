#!/usr/bin/env bash
set +x
set +a
set -euo pipefail
umask 077
export LC_ALL=C

# Only shell builtins may handle the credentials before they reach GnuPG's FDs.
export -n RELEASE_GPG_PRIVATE_KEY RELEASE_GPG_PASSPHRASE RELEASE_GPG_FINGERPRINT
unset GNUPGHOME GPG_AGENT_INFO GPG_TTY SSH_AUTH_SOCK

fail() {
    printf 'Release signing: %s\n' "$1" >&2
    exit 1
}

[[ $# == 4 ]] || fail 'usage: sign-candidate.sh CANDIDATE VERSION ZIP EXPECTED_MANIFEST_SHA256'
[[ $4 =~ ^[0-9a-fA-F]{64}$ ]] || fail 'expected a full manifest SHA-256 from the verified rehearsal record'
[[ ${RELEASE_GPG_FINGERPRINT:-} =~ ^[0-9a-fA-F]{40}$ ]] || fail 'expected a full primary fingerprint'
[[ ${RELEASE_GPG_PRIVATE_KEY:-} == '-----BEGIN PGP PRIVATE KEY BLOCK-----'* ]] || fail 'expected an armored private key'
[[ -n ${RELEASE_GPG_PASSPHRASE:-} && ${#RELEASE_GPG_PASSPHRASE} -le 400 &&
   $RELEASE_GPG_PASSPHRASE != *[$'\r\n']* ]] || fail 'expected a nonempty single-line passphrase of at most 400 bytes'
fingerprint=${RELEASE_GPG_FINGERPRINT^^}

helper=$(dirname -- "${BASH_SOURCE[0]}")/central-bundle.py
candidate=$(realpath -e -- "$1")
version=$2
output_parent=$(realpath -e -- "$(dirname -- "$3")")
zip=$output_parent/$(basename -- "$3")
[[ -d $candidate && -d $output_parent && $zip == *.zip && $zip != "$candidate/"* &&
   ! -e $zip && ! -L $zip ]] || fail 'expected a candidate directory and a new .zip path outside it'

scratch=$(mktemp -d /tmp/herdr-sign.XXXXXXXX)
sign_home=$scratch/signing
public_home=$scratch/public
stage=
stop_gpg() {
    [[ ! -d $1 ]] || timeout -k 2 10 gpgconf --homedir "$1" --kill all >/dev/null 2>&1
}
cleanup() {
    local status=$? home
    for home in "$sign_home" "$public_home"; do
        if ! stop_gpg "$home"; then
            printf 'Release signing: failed to stop isolated GnuPG processes\n' >&2
            status=1
        fi
    done
    if ! rm -rf -- "$scratch" ${stage:+"$stage"} >/dev/null 2>&1; then
        printf 'Release signing: failed to remove private signing directory\n' >&2
        status=1
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

# Preflight and assembly must use the same snapshot of the digest-pinned manifest.
snapshot=$scratch/candidate
cp -a -- "$candidate" "$snapshot" >/dev/null 2>&1 || fail 'could not snapshot candidate'
manifest=$snapshot/manifest.json
[[ -f $manifest && ! -L $manifest ]] || fail 'expected a regular candidate manifest'
actual=$(sha256sum 2>/dev/null < "$manifest") || fail 'could not hash candidate manifest'
[[ ${actual%% *} == "${4,,}" ]] || fail 'manifest SHA-256 mismatch'
python3 "$helper" preflight "$snapshot" --version="$version" >/dev/null 2>&1 || fail 'candidate preflight failed'

mkdir -m 700 -- "$sign_home" "$public_home"
pinentry=$(type -P false)
printf '%s\n' 'allow-preset-passphrase' 'no-allow-external-cache' 'disable-scdaemon' \
    'max-cache-ttl 300' "pinentry-program $pinentry" > "$sign_home/gpg-agent.conf"
preset=$(gpgconf --list-dirs libexecdir)/gpg-preset-passphrase
[[ -x $preset ]] || fail 'gpg-preset-passphrase is unavailable'
gpg=(gpg --no-options --batch --no-tty --disable-dirmngr
    --no-auto-key-locate --no-auto-key-retrieve --no-auto-key-import)
sign_gpg=("${gpg[@]}" --homedir "$sign_home")
if ! printf '%s\n' "$RELEASE_GPG_PRIVATE_KEY" | timeout -k 2 30 "${sign_gpg[@]}" \
    --pinentry-mode loopback --passphrase-fd 3 --import 3< <(printf '%s\n' "$RELEASE_GPG_PASSPHRASE") \
    >/dev/null 2>&1; then
    fail 'private-key import failed'
fi
unset RELEASE_GPG_PRIVATE_KEY

# A subkey fingerprint or a public-only/stub primary is not sufficient.
if ! grip=$(timeout -k 2 15 "${sign_gpg[@]}" --with-colons --with-keygrip --list-secret-keys 2>/dev/null |
    awk -F: -v expected="$fingerprint" '
        $1 == "sec" { count++; primary = ($12 ~ /s/ && $15 == "+") }
        $1 == "ssb" { primary = 0 }
        primary && $1 == "fpr" { matches = ($10 == expected) }
        primary && $1 == "grp" { grip = $10 }
        END { if (count != 1 || !matches || grip !~ /^[A-F0-9]+$/ || length(grip) != 40) exit 1; print grip }
    '); then
    fail 'import must contain exactly the pinned signing primary fingerprint with its secret key'
fi
if ! printf '%s\n' "$RELEASE_GPG_PASSPHRASE" | GNUPGHOME="$sign_home" timeout -k 2 15 "$preset" --preset "$grip" >/dev/null 2>&1; then
    fail 'could not initialize the isolated GnuPG agent cache'
fi
unset RELEASE_GPG_PASSPHRASE

# Stage on the destination filesystem so publication can use a no-clobber hard link.
stage=$(mktemp -d -- "$output_parent/.herdr-sign.XXXXXXXX" 2>/dev/null) || fail 'could not stage signed bundle'
staged_zip=$stage/central.zip
timeout -k 2 240 python3 "$helper" assemble "$snapshot" "$staged_zip" --version="$version" \
    --gnupg-home "$sign_home" --fingerprint "$fingerprint" >/dev/null 2>&1 || fail 'signing failed or signed bundle verification failed'

if ! { timeout -k 2 15 "${sign_gpg[@]}" --export "$fingerprint" |
    timeout -k 2 15 "${gpg[@]}" --homedir "$public_home" --import; } >/dev/null 2>&1; then
    fail 'could not import pinned public key into the verification keyring'
fi
if ! stop_gpg "$sign_home" || ! rm -rf -- "$sign_home" >/dev/null 2>&1; then
    fail 'could not retire isolated signing keyring'
fi
GNUPGHOME="$public_home" timeout -k 2 240 python3 "$helper" check "$snapshot" "$staged_zip" --version="$version" \
    --gnupg-home "$public_home" --fingerprint "$fingerprint" >/dev/null 2>&1 || fail 'public-key-only bundle verification failed'
ln -T -- "$staged_zip" "$zip" >/dev/null 2>&1 || fail 'could not publish verified bundle to a new ZIP path'
printf 'Release signing: signed bundle verified\n'
