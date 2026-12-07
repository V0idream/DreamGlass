# A read-only request loop. The child exits on EOF or after four seconds without a request.
exec 2>/dev/null
read_node() {
    value=
    [ -r "$1" ] && IFS= read -r value < "$1"
    [ -n "$value" ]
}

emit_percent() {
    read_node "$1" || return 1
    key="$2"
    set -- ${value%%\%*}
    [ "$#" = 1 ] || return 1
    case "$1" in *[!0-9]*|'') return 1;; esac
    [ "$1" -le 100 ] || return 1
    printf '%s=%s\n' "$key" "$1"
}

emit_clock() {
    read_node "$1" || return 1
    clock_now="$value"
    case "$clock_now" in *[!0-9]*|'') return 1;; esac
    [ "$clock_now" -gt 0 ] || return 1
    clock_max=0
    if read_node "$2"; then
        for frequency in $value; do
            case "$frequency" in *[!0-9]*|'') ;; *) [ "$frequency" -le "$clock_max" ] || clock_max="$frequency";; esac
        done
    fi
    if [ "$clock_max" -lt "$clock_now" ] && read_node "$3"; then
        case "$value" in *[!0-9]*|'') ;; *) clock_max="$value";; esac
    fi
    printf '%s=%s %s\n' "$4" "$clock_now" "$clock_max"
    [ "$clock_max" -ge "$clock_now" ]
}

while IFS= read -r -t 4 request; do
    [ "$request" = sample ] || break
    if read_node /proc/stat; then printf 'cpu=%s\n' "$value"; fi

    # Read both values from the same power supply. Identify the primary gauge for vendor unit handling.
    for battery in /sys/class/power_supply/battery /sys/class/power_supply/bms; do
        if read_node "$battery/capacity"; then printf 'battery_level=%s\n' "$value"; fi
        if read_node "$battery/current_now"; then
            current="$value"
            if read_node "$battery/voltage_now"; then
                printf '%s_power=%s %s\n' "${battery##*/}" "$current" "$value"
            fi
        fi
    done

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
    # KGSL versions can clear their counters on either read when the GPU is off.
    if ! emit_percent "$kgsl/gpu_busy_percentage" gpu_pct && ! emit_percent /sys/kernel/gpu/gpu_busy gpu_pct; then
        if read_node "$kgsl/gpubusy"; then printf 'gpu_busy=%s\n' "$value"; fi
        if read_node /sys/kernel/ged/hal/gpu_utilization; then printf 'gpu_ged=%s\n' "$value"; fi
        for device in /sys/class/misc/mali[0-9]*/device; do
            emit_percent "$device/utilization" gpu_devfreq_pct && break
        done
        for device in /sys/class/devfreq/gpu /sys/class/devfreq/*.gpu /sys/class/devfreq/*mali*; do
            if read_node "$device/load"; then
                case "$value" in *%*) printf 'gpu_devfreq_pct=%s\n' "$value";; esac
            fi
        done
    fi

    have_gpu_clock=0
    for device in "$kgsl/devfreq" /sys/class/devfreq/gpu /sys/class/devfreq/*.gpu /sys/class/devfreq/*mali*; do
        if emit_clock "$device/cur_freq" "$device/available_frequencies" "$device/max_freq" gpu_clock; then
            have_gpu_clock=1
            break
        fi
    done
    if [ "$have_gpu_clock" = 0 ]; then
        emit_clock "$kgsl/gpuclk" "$kgsl/gpu_available_frequencies" "$kgsl/max_gpuclk" gpu_clock
    fi
    printf 'end\n'
done
