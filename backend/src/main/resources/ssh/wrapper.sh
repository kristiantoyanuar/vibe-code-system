# Runs one job (docs/ssh-tools-design.md). Started with setsid, so this shell leads the job's process group.
# $0 is <job folder>/run.sh, $1 the most seconds the command may take.
dir=${0%/*}
max=$1
# Caught, not ignored: the command gets the default again, and this shell lives to write the exit code.
trap : TERM HUP
echo $$ > "$dir/pid"
cd "$HOME" || exit 1
(
    cwd=$(cat "$dir/cwd")
    if [ -n "$cwd" ]; then cd -- "$cwd" || exit 1; fi
    exec sh "$dir/command"
) < /dev/null >> "$dir/output.log" 2>&1 &
child=$!
(
    trap 'kill "$timer" 2>/dev/null; exit 0' TERM
    sleep "$max" &
    timer=$!
    wait "$timer"
    trap '' TERM
    : > "$dir/timed_out"
    kill -s TERM -- "-$$"
    sleep 10
    kill -s KILL -- "-$$"
) > /dev/null 2>&1 &
watchdog=$!
while :; do
    wait "$child"
    code=$?
    kill -0 "$child" 2>/dev/null || break
done
echo "$code" > "$dir/exit.tmp" && mv "$dir/exit.tmp" "$dir/exit"
# After a time limit the watchdog stays, to kill what TERM did not.
[ -f "$dir/timed_out" ] || kill "$watchdog" 2>/dev/null
exit 0
