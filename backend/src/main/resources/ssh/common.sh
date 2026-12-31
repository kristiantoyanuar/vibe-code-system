# Shared by the scripts sent to the remote server. Everything after the first line below is the answer; anything the
# server's shell start-up printed before it is ignored.
umask 077
root=$HOME/.semcp-jobs
echo semcp-begin

# The job's wrapper still runs. Its command line names the job folder, so a reused process number does not count.
alive() {
    pid=$(cat "$1/pid" 2>/dev/null)
    [ -n "$pid" ] && grep -qF "$1/run.sh" "/proc/$pid/cmdline" 2>/dev/null
}

# Prints: state <id> <state> <exit code or -> <end time or ->
report() {
    d=$root/$1
    if [ ! -d "$d" ]; then echo "state $1 missing - -"; return; fi
    # First, so that the files read after it are final when the wrapper is gone.
    if alive "$d"; then echo "state $1 running - -"; return; fi
    code=$(cat "$d/exit" 2>/dev/null)
    if [ -f "$d/stopped" ]; then s=stopped; f=$d/stopped
    elif [ -f "$d/timed_out" ]; then s=timed_out; f=$d/timed_out
    elif [ -n "$code" ]; then if [ "$code" = 0 ]; then s=done; else s=failed; fi; f=$d/exit
    else s=lost; f=
    fi
    ended=-
    if [ -n "$f" ]; then ended=$(stat -c %Y "$f" 2>/dev/null || echo -); fi
    echo "state $1 $s ${code:--} $ended"
}
