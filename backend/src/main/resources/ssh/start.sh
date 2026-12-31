# Set before this: id, max, command64, cwd64, wrapper64.
mkdir -p "$root" || exit 70
# Folders of jobs that ended more than 7 days ago go.
find "$root" -mindepth 2 -maxdepth 2 -name exit -mtime +7 2>/dev/null | while read -r old; do rm -rf "${old%/exit}"; done
dir=$root/$id
mkdir "$dir" || exit 71
printf %s "$command64" | base64 -d > "$dir/command" || exit 72
printf %s "$cwd64" | base64 -d > "$dir/cwd" || exit 72
printf %s "$wrapper64" | base64 -d > "$dir/run.sh" || exit 72
: > "$dir/output.log"
command -v setsid > /dev/null || { echo "setsid is not installed on the server" >&2; exit 73; }
setsid sh "$dir/run.sh" "$max" < /dev/null > /dev/null 2>&1 &
n=0
while [ ! -f "$dir/pid" ] && [ "$n" -lt 100 ]; do sleep 0.1; n=$((n + 1)); done
[ -f "$dir/pid" ] || exit 74
echo end
