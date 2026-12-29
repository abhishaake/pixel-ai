#!/usr/bin/env bash
# For the sign-in of the admin page. Run it on the server itself, it does not work from outside.
#
#   tools/admin-login.sh password   sets a new password, signs everybody out and opens a lock
#   tools/admin-login.sh unlock     opens the sign-in again after 3 wrong tries. The password stays
#
# Asks for the admin key when admin_api_key is not set. Another port: PORT=8081 tools/admin-login.sh unlock
set -euo pipefail
what=${1:-}
[[ $# -eq 1 && ( $what == password || $what == unlock ) ]] || { sed -n '4,7s/^# *//p' "$0"; exit 2; }

ask () { # Shows nothing while somebody types, and leaves nothing in the history
  local typed
  IFS= read -rsp "$1: " typed; echo >&2 # IFS: a space at the end belongs to the password
  printf '%s' "$typed"
}

key=${admin_api_key:-}
[[ -n $key ]] || key=$(ask 'Admin key')
password=
if [[ $what == password ]]; then
  password=$(ask 'New password, at least 12 characters')
  [[ $password == "$(ask 'Once more')" ]] || { echo 'These were not the same. Nothing was changed.' >&2; exit 1; }
fi

# Key and password go through pipes, so nobody sees them in the list of programs
said=$(printf '%s' "$password" | curl -sS --noproxy '*' --max-time 30 -w '\n%{http_code}' -X POST -H @<(printf 'X-Admin-Key: %s\n' "$key") \
  -H 'Content-Type: text/plain; charset=utf-8' --data-binary @- "http://localhost:${PORT:-8080}/api/v2/admin/login/$what") || {
  echo 'The server does not answer. Is it running, and is the port right?' >&2; exit 1; }
case ${said##*$'\n'} in
  200) [[ $what == password ]] && echo 'The new password works now. Everybody was signed out.' || echo 'The sign-in is open again.' ;;
  404) echo 'Refused. The admin key is wrong, or this is not the server itself.' >&2; exit 1 ;;
  *) echo "That did not work: $said" >&2; exit 1 ;;
esac
