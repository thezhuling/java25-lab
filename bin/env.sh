# Sourced by the other scripts. Override JAVA11_HOME / JAVA25_HOME if the lookup fails.
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
find_jdk() {
  if [ -x /usr/libexec/java_home ]; then /usr/libexec/java_home -F -v "$1" 2>/dev/null
  else ls -d /usr/lib/jvm/*"$1"* 2>/dev/null | head -1; fi
}
JAVA11_HOME=${JAVA11_HOME:-$(find_jdk 11 || true)}
JAVA25_HOME=${JAVA25_HOME:-$(find_jdk 25 || true)}
for v in 11 25; do
  h=JAVA${v}_HOME
  [ -x "${!h}/bin/java" ] || { echo "JDK $v not found, set $h" >&2; exit 1; }
done
RUNS=$ROOT/runs; mkdir -p "$RUNS"

# The JDK of a module: 11 for legacy, 25 for the rest. A module with a file named "jdk" holding a number, such as 27, needs
# at least that version, taken from LAB_NEWER_JDK.
jdk_for() { # module
  [ "$1" != legacy ] || { echo "$JAVA11_HOME"; return; }
  [ -f "$ROOT/$1/jdk" ] || { echo "$JAVA25_HOME"; return; }
  local want have; want=$(tr -dc 0-9 <"$ROOT/$1/jdk")
  have=$(sed -n 's/^JAVA_VERSION="\([0-9]*\).*/\1/p' "${LAB_NEWER_JDK:-}/release" 2>/dev/null || true)
  [ "${have:-0}" -ge "$want" ] || { echo "$1 needs JDK $want or later: set LAB_NEWER_JDK to its home (now: ${LAB_NEWER_JDK:-not set}, version ${have:-unknown})" >&2; return 1; }
  echo "$LAB_NEWER_JDK"
}

# MODERN_JAVA_HOME and MODERN_JVM_ARGS change the JVM of modern only, for bin/up and for both sides of bin/bench.
# Both services get the same time zone. The legacy one also needs the charset its SOAP code silently relies on.
jvm_for() {
  case $1 in
    legacy) echo "$JAVA11_HOME/bin/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=GB18030 -Dsun.jnu.encoding=UTF-8" ;;
    modern) echo "${MODERN_JAVA_HOME:-$JAVA25_HOME}/bin/java -Duser.timezone=Asia/Shanghai ${MODERN_JVM_ARGS:-}" ;;
  esac
}
wait_http() { # url seconds
  for _ in $(seq $(($2 * 5))); do curl -sf -o /dev/null "$1" && return; sleep .2; done
  echo "not up after $2 s: $1" >&2; return 1
}
sql() { docker exec -i java25-lab-mysql mysql --default-character-set=utf8mb4 -uroot -plab "$@" 2> >(grep -v 'Using a password' >&2); }

# Locks. All worktrees share one MySQL, the same ports and the same CPU, so the locks live in the shared git directory.
#   exclusive  a measurement: nothing else may run      shared  builds and functional runs: together, but never during a measurement
# A lock is a symlink whose target names the owner (pid|start time|who). It counts only while that process lives, so
# there is nothing to clean up after a crash. Children of the exclusive owner pass, they inherit LAB_LOCK.
LOCKS=$(git -C "$ROOT" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || echo "$RUNS")/lab-locks
mkdir -p "$LOCKS"
started() { LC_ALL=C ps -o lstart= -p "$1" 2>/dev/null || true; }
me() { echo "$$|$(started $$)|$ROOT ${0##*/}"; }
owner() { # lock file; prints the owner if it is still alive
  local t pid at; t=$(readlink "$1") || return 0
  pid=${t%%|*}; at=${t#*|}; at=${at%%|*}
  [ -n "$at" ] && [ "$(started "$pid")" = "$at" ] && echo "$t" || true
}
measuring() { # prints the exclusive owner, unless that is one of our parents
  local o; o=$(owner "$LOCKS/exclusive"); [ "$o" = "${LAB_LOCK:-}" ] || echo "$o"
}
refuse() { echo "REFUSED ${0##*/}: $*" >&2; exit 75; }
# Register first, look second, on both sides: two processes starting together can both refuse, never both run.
shared_lock() {
  ln -sfn "$(me)" "$LOCKS/shared.$$"
  local o; o=$(measuring)
  [ -z "$o" ] || { rm -f "$LOCKS/shared.$$"; refuse "a measurement is running: $o"; }
}
exclusive_lock() {
  local o f; o=$(owner "$LOCKS/exclusive")
  if [ -n "$o" ]; then [ "$o" = "${LAB_LOCK:-}" ] && return; refuse "a measurement is running: $o"; fi
  rm -f "$LOCKS/exclusive"
  o=$(me); ln -sn "$o" "$LOCKS/exclusive" 2>/dev/null || refuse "another measurement just started"
  for f in "$LOCKS"/shared.*; do
    [ -L "$f" ] || continue
    if [ -n "$(owner "$f")" ]; then rm -f "$LOCKS/exclusive"; refuse "still running: $(readlink "$f")"; fi
    rm -f "$f"
  done
  export LAB_LOCK=$o
}

# Ports are fixed, so a health check alone could be answered by the service of another worktree.
listener() { command -v lsof >/dev/null || refuse "lsof is needed to check ports"; lsof -nP -t -iTCP:"$1" -sTCP:LISTEN 2>/dev/null || true; }
port_free() { # port...
  local p l; for p; do l=$(listener "$p")
    [ -z "$l" ] || refuse "port $p is taken by $(ps -o pid=,command= -p "$(echo $l | tr ' ' ,)" | cut -c1-300)"
  done
}
port_ours() { # name port: the listener must be the process this worktree started
  local l; l=$(listener "$2")
  [ -n "$l" ] || refuse "$1 is not running on port $2, run bin/up first"
  [ "$l" = "$(cat "$RUNS/$1.pid" 2>/dev/null)" ] || refuse "port $2 belongs to pid $l, which is not the $1 of this worktree"
}
