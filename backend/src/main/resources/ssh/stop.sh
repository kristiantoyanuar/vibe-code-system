# Set before this: id, force.
dir=$root/$id
if alive "$dir"; then
    pid=$(cat "$dir/pid")
    : > "$dir/stopped"
    if [ "$force" = 0 ]; then
        kill -s TERM -- "-$pid" 2>/dev/null
        n=0
        while kill -s 0 -- "-$pid" 2>/dev/null && [ "$n" -lt 50 ]; do sleep 0.2; n=$((n + 1)); done
    fi
    kill -s KILL -- "-$pid" 2>/dev/null
    n=0
    while alive "$dir" && [ "$n" -lt 25 ]; do sleep 0.2; n=$((n + 1)); done
fi
report "$id"
echo end
