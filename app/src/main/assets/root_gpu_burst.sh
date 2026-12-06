#!/system/bin/sh
# The companion sends bounded CLOCK_BOOTTIME deadlines. EOF or expiry releases the lease.
PATH=/system/bin
export PATH
[ "$(id -u)" = 0 ] || exit 13

clock_ms() {
    read -r uptime unused </proc/uptime || return 1
    seconds=${uptime%.*}
    hundredths=${uptime#*.}
    hundredths=${hundredths#0}
    now=$((seconds * 1000 + ${hundredths:-0} * 10))
}

valid_request() {
    case "$1" in peak|sustain) ;; *) return 1 ;; esac
    case "$2" in ''|*[!0-9]*) return 1 ;; esac
    [ "${#2}" -le 15 ] && clock_ms &&
        [ "$2" -gt "$now" ] && [ "$2" -le "$((now + 420))" ]
}

deadline=$1
phase=$2
valid_request "$phase" "$deadline" || exit 24

kgsl=/sys/class/kgsl/kgsl-3d0
gpu=
gpu_peak=performance
gpu_high=performance
if [ -w "$kgsl/min_pwrlevel" ] && read -r cap <"$kgsl/max_pwrlevel"; then
    case "$cap" in
        [0-9]|[0-9][0-9]) gpu="$kgsl/min_pwrlevel"; gpu_peak=$cap ;;
    esac
fi
for dir in "$kgsl/devfreq" /sys/class/devfreq/*.gpu; do
    [ -z "$gpu" ] || break
    [ -w "$dir/governor" ] && [ -r "$dir/available_governors" ] || continue
    if [ "$dir" != "$kgsl/devfreq" ]; then
        tr '\000' '\n' <"$dir/device/of_node/compatible" 2>/dev/null |
            grep -Eq '^arm,(mali|immortalis)(-|$)' || continue
    fi
    read -r governors <"$dir/available_governors" || continue
    case " $governors " in *' performance '*) gpu="$dir/governor"; break ;; esac
done

# Boost one fast CPU policy briefly. Let frequency and thermal limits remain with the kernel.
cpu=
top=0
for policy in /sys/devices/system/cpu/cpufreq/policy*; do
    [ -w "$policy/scaling_governor" ] && [ -r "$policy/scaling_available_governors" ] &&
        [ -r "$policy/cpuinfo_max_freq" ] || continue
    read -r governors <"$policy/scaling_available_governors" || continue
    case " $governors " in *' performance '*) ;; *) continue ;; esac
    read -r ceiling <"$policy/cpuinfo_max_freq" || continue
    case "$ceiling" in ''|*[!0-9]*) continue ;; esac
    if [ "$ceiling" -gt "$top" ]; then
        top=$ceiling
        cpu="$policy/scaling_governor"
    fi
done
lock=${gpu:-$cpu}
[ -n "$lock" ] || exit 21
exec 9<"$lock" || exit 22
# Android mksh closes its saved descriptor on exec unless lent explicitly.
toybox flock -n 3 3<&9 || exit 22

gpu_original=
if [ -n "$gpu" ]; then
    read -r gpu_original <"$gpu" || exit 23
    if [ "$gpu" = "$kgsl/min_pwrlevel" ]; then
        case "$gpu_original" in [0-9]|[0-9][0-9]) ;; *) exit 23 ;; esac
        if [ "$gpu_original" -le "$gpu_peak" ]; then
            gpu_peak=$gpu_original
        fi
        distance=$((gpu_original - gpu_peak))
        # Level indices increase as clocks decrease. Sustain above the middle of the range.
        if [ "$distance" -ge 2 ]; then
            steps=$((distance / 3))
            [ "$steps" -gt 0 ] || steps=1
            gpu_high=$((gpu_peak + steps))
        else
            gpu_high=$gpu_peak
        fi
    else
        case "$gpu_original" in ''|*[!a-zA-Z0-9_-]*) exit 23 ;; esac
    fi
fi
cpu_original=
if [ -n "$cpu" ]; then
    read -r cpu_original <"$cpu" || cpu=
    case "$cpu_original" in ''|*[!a-zA-Z0-9_-]*) cpu= ;; esac
fi

set_gpu() {
    [ -n "$gpu" ] || return 0
    read -r current <"$gpu" || return 1
    case "$current" in "$gpu_original"|"$gpu_peak"|"$gpu_high") ;; *) return 0 ;; esac
    [ "$current" = "$1" ] || printf '%s\n' "$1" >"$gpu"
}
restore_cpu() {
    [ -n "$cpu" ] || return 0
    read -r current <"$cpu" || return 1
    if [ "$current" = performance ] && [ "$cpu_original" != performance ]; then
        printf '%s\n' "$cpu_original" >"$cpu"
    fi
}
restore_all() {
    restore_cpu
    set_gpu "$gpu_original"
}
apply_request() {
    if [ "$phase" = peak ]; then
        set_gpu "$gpu_peak"
        if [ -n "$cpu" ] && read -r current <"$cpu" && [ "$current" = "$cpu_original" ]; then
            printf '%s\n' performance >"$cpu"
            cpu_until=$deadline
        fi
    else
        set_gpu "$gpu_high"
    fi
}

# The parent and its independent watchdog both have the original values and hold the lock.
# If either exits early, the other handles expiry or stops on EOF.
trap 'restore_all' EXIT
trap 'exit 25' HUP INT TERM
exec 7<&0 || exit 24
(
    trap 'restore_all' EXIT
    trap '' HUP INT TERM
    valid_request "$phase" "$deadline" || exit 24
    cpu_until=0
    apply_request
    while clock_ms && [ "$now" -lt "$deadline" ]; do
        if [ "$cpu_until" -ne 0 ] && [ "$now" -ge "$cpu_until" ]; then
            restore_cpu
            cpu_until=0
        fi
        next_check=$deadline
        if [ "$cpu_until" -ne 0 ] && [ "$cpu_until" -lt "$next_check" ]; then
            next_check=$cpu_until
        fi
        wait_ms=$((next_check - now))
        # Android mksh's read -t does not reliably accept fractional seconds.
        if record=$(toybox timeout "$(printf '0.%03d' "$wait_ms")" sh -c 'IFS= read -r line && printf "%s\n" "$line"' 0<&7); then
            next_phase=${record%% *}
            next_deadline=${record#* }
            valid_request "$next_phase" "$next_deadline" || continue
            [ "$next_deadline" -gt "$deadline" ] || continue
            phase=$next_phase
            deadline=$next_deadline
            apply_request
        else
            # A timeout at the CPU deadline still leaves the GPU lease renewable.
            # EOF from the app returns a different status.
            [ "$?" -eq 124 ] || break
        fi
    done
) <&7 &
wait "$!"
