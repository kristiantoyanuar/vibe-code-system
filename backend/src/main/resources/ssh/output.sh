# Set before this: id, wait, offset (or -1 for the last lines), lines, limit.
dir=$root/$id
log=$dir/output.log
if [ -f "$log" ]; then
    deadline=$(($(date +%s) + wait))
    while [ "$(date +%s)" -lt "$deadline" ] && alive "$dir"; do
        # With an offset, new output ends the wait. Without one, only the end of the job does.
        if [ "$offset" -ge 0 ] && [ "$(wc -c < "$log")" -gt "$offset" ]; then break; fi
        sleep 0.2
    done
fi
# The state before the size: output of an ended job is then complete.
report "$id"
if [ -f "$log" ]; then
    size=$(($(wc -c < "$log")))
    chunk=$dir/.chunk.$$
    if [ "$offset" -ge 0 ]; then
        start=$offset
        [ "$start" -le "$size" ] || start=$size
        length=$((size - start))
        [ "$length" -le "$limit" ] || length=$limit
        tail -c "+$((start + 1))" "$log" | head -c "$length" > "$chunk"
    else
        head -c "$size" "$log" | tail -c "$limit" | tail -n "$lines" > "$chunk"
        start=$((size - $(wc -c < "$chunk")))
    fi
    echo "size $size"
    echo "start $start"
    echo data
    base64 < "$chunk"
    rm -f "$chunk"
fi
echo end
