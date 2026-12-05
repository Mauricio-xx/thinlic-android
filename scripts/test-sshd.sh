#!/bin/bash
#
# Starts a throwaway SSH server for the transport integration tests, and prints
# the environment they need.
#
#   eval "$(scripts/test-sshd.sh)"   # start it and export the variables
#   swift test                       # integration tests now run
#   scripts/test-sshd.sh --stop      # shut it down
#
# No root: sshd runs as the invoking user on a high port with its own host key
# and config. Because it cannot change uid, it can only authenticate the user
# running it, which is all the tests need.
#
# Without this the integration tests skip, so `swift test` stays green on a
# machine with no sshd.
set -euo pipefail

DIR="${THINLIC_SSHD_DIR:-${TMPDIR:-/tmp}/thinlic-test-sshd}"
PORT="${THINLIC_SSHD_PORT:-2222}"
SSHD="${SSHD_BIN:-/usr/bin/sshd}"

stop() {
    if [ -f "$DIR/sshd.pid" ]; then
        kill "$(cat "$DIR/sshd.pid")" 2>/dev/null || true
        rm -f "$DIR/sshd.pid"
        echo "# stopped the test sshd" >&2
    else
        echo "# no test sshd running (no $DIR/sshd.pid)" >&2
    fi
}

if [ "${1:-}" = "--stop" ]; then
    stop
    exit 0
fi

if [ ! -x "$SSHD" ]; then
    echo "No sshd at $SSHD. Install openssh, or set SSHD_BIN." >&2
    exit 1
fi

mkdir -p "$DIR"
chmod 700 "$DIR"

if [ ! -f "$DIR/host_ed25519" ]; then
    ssh-keygen -q -t ed25519 -f "$DIR/host_ed25519" -N "" -C "thinlic-test-host"
    echo "# generated a host key in $DIR" >&2
fi

# The tests write this file themselves, with the public half of a key they
# generate per run. sshd re-reads it on every connection, so it never has to be
# restarted.
touch "$DIR/authorized_keys"
chmod 600 "$DIR/authorized_keys" "$DIR/host_ed25519"

# StrictModes off because the tests rewrite authorized_keys and sshd would
# otherwise refuse the permissions. UsePAM off because PAM needs root.
# PasswordAuthentication off for the same reason: a rootless sshd cannot check
# a system password, so the tests use keys.
cat > "$DIR/sshd_config" <<EOF
Port $PORT
ListenAddress 127.0.0.1
HostKey $DIR/host_ed25519
AuthorizedKeysFile $DIR/authorized_keys
PidFile $DIR/sshd.pid
StrictModes no
UsePAM no
PasswordAuthentication no
PubkeyAuthentication yes
AllowTcpForwarding yes
PermitOpen any
LogLevel VERBOSE
EOF

if [ -f "$DIR/sshd.pid" ] && kill -0 "$(cat "$DIR/sshd.pid")" 2>/dev/null; then
    echo "# test sshd already running on 127.0.0.1:$PORT" >&2
else
    "$SSHD" -f "$DIR/sshd_config" -E "$DIR/sshd.log"
    echo "# test sshd listening on 127.0.0.1:$PORT (log: $DIR/sshd.log)" >&2
fi

# Printed on stdout so the caller can eval it.
echo "export THINLIC_SSH_HOST=127.0.0.1"
echo "export THINLIC_SSH_PORT=$PORT"
echo "export THINLIC_SSH_USER=$(id -un)"
echo "export THINLIC_SSH_AUTHORIZED_KEYS=$DIR/authorized_keys"
echo "export THINLIC_SSH_HOSTKEY_PUB=$DIR/host_ed25519.pub"
