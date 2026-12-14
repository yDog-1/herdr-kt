#!/usr/bin/env bash
lock_dir="${HOME}/.cache/herdr-android-e2e"
mkdir -p "$lock_dir"
[[ -O "$lock_dir" && ! -L "$lock_dir" ]] || { echo 'unsafe emulator lock directory' >&2; exit 1; }
exec 9>"$lock_dir/emulator.lock"
flock -w 300 9 || { echo 'emulator port lock deadline expired' >&2; exit 1; }
