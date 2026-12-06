# A read-only request loop. The child exits on EOF or after four seconds without a request.
exec 2>/dev/null
read_node() {
    value=
    [ -r "$1" ] && IFS= read -r value < "$1"
    [ -n "$value" ]
}

while IFS= read -r -t 4 request; do
    [ "$request" = sample ] || break
    if read_node /proc/stat; then printf 'cpu=%s\n' "$value"; fi

    cpu_now=0
    cpu_max=0
    for policy in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do
        if read_node "$policy/cpuinfo_cur_freq" || read_node "$policy/scaling_cur_freq"; then
            case "$value" in *[!0-9]*|'') ;; *) [ "$value" -le "$cpu_now" ] || cpu_now="$value";; esac
        fi
        if read_node "$policy/cpuinfo_max_freq" || read_node "$policy/scaling_max_freq"; then
            case "$value" in *[!0-9]*|'') ;; *) [ "$value" -le "$cpu_max" ] || cpu_max="$value";; esac
        fi
    done
    printf 'cpu_clock=%s %s\n' "$cpu_now" "$cpu_max"

    kgsl=/sys/class/kgsl/kgsl-3d0
    if read_node "$kgsl/gpu_busy_percentage"; then
        printf 'gpu_pct=%s\n' "$value"
    elif read_node "$kgsl/gpubusy"; then
        printf 'gpu_busy=%s\n' "$value"
    elif read_node /sys/kernel/ged/hal/gpu_utilization; then
        printf 'gpu_ged=%s\n' "$value"
    else
        for device in /sys/class/devfreq/gpu /sys/class/devfreq/*.gpu /sys/class/devfreq/*mali*; do
            if read_node "$device/load"; then
                case "$value" in *%*) printf 'gpu_pct=%s\n' "$value"; break;; esac
            fi
        done
    fi

    for device in "$kgsl/devfreq" /sys/class/devfreq/gpu /sys/class/devfreq/*.gpu /sys/class/devfreq/*mali*; do
        read_node "$device/cur_freq" || continue
        gpu_now="$value"
        gpu_max=0
        if read_node "$device/available_frequencies"; then
            for frequency in $value; do
                case "$frequency" in *[!0-9]*|'') ;; *) [ "$frequency" -le "$gpu_max" ] || gpu_max="$frequency";; esac
            done
        fi
        if [ "$gpu_max" = 0 ] && read_node "$device/max_freq"; then gpu_max="$value"; fi
        printf 'gpu_clock=%s %s\n' "$gpu_now" "$gpu_max"
        break
    done
    if [ ! -d "$kgsl/devfreq" ] && read_node "$kgsl/gpuclk"; then
        gpu_now="$value"
        gpu_max=0
        if read_node "$kgsl/max_gpuclk"; then gpu_max="$value"; fi
        printf 'gpu_clock_fallback=%s %s\n' "$gpu_now" "$gpu_max"
    fi
    printf 'end\n'
done
