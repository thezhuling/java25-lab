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

# Both services get the same time zone. The legacy one also needs the charset its SOAP code silently relies on.
jvm_for() {
  case $1 in
    legacy) echo "$JAVA11_HOME/bin/java -Duser.timezone=Asia/Shanghai -Dfile.encoding=GB18030 -Dsun.jnu.encoding=UTF-8" ;;
    modern) echo "$JAVA25_HOME/bin/java -Duser.timezone=Asia/Shanghai" ;;
  esac
}
wait_http() { # url seconds
  for _ in $(seq $(($2 * 5))); do curl -sf -o /dev/null "$1" && return; sleep .2; done
  echo "not up after $2 s: $1" >&2; return 1
}
sql() { docker exec -i java25-lab-mysql mysql --default-character-set=utf8mb4 -uroot -plab "$@" 2> >(grep -v 'Using a password' >&2); }
