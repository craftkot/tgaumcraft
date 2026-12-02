#!/usr/bin/env bash

# Wait until the X server started by the real-client smoke accepts X11 queries.
# A fixed sleep is not a readiness check on a loaded hosted runner.
wait_for_xvfb() {
  local pid="$1"
  local display="$2"
  local display_file="$3"
  local probe_file="$4"
  local log_file="$5"
  local status_file="$6"
  local max_polls="$7"
  [[ -n "$max_polls" ]] || max_polls=120

  if [[ ! "$pid" =~ ^[0-9]+$ || -z "$display" || -z "$display_file" \
      || -z "$probe_file" || -z "$log_file" || -z "$status_file" \
      || ! "$max_polls" =~ ^[1-9][0-9]*$ ]]; then
    echo "X_SERVER=FAIL invalid_wait_arguments" | tee -a "$status_file" >&2
    return 2
  fi

  for attempt in $(seq 1 "$max_polls"); do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "X_SERVER=FAIL process_exited display=$display polls=$attempt" \
        | tee -a "$status_file" >&2
      if [[ -f "$log_file" ]]; then cat "$log_file" >&2; fi
      return 1
    fi

    if xdpyinfo -display "$display" > "$display_file" 2> "$probe_file"; then
      echo "X_SERVER=PASS display=$display polls=$attempt" | tee -a "$status_file"
      return 0
    fi
    sleep 0.25
  done

  echo "X_SERVER=FAIL display_not_ready display=$display polls=$max_polls" \
    | tee -a "$status_file" >&2
  if [[ -f "$probe_file" ]]; then cat "$probe_file" >&2; fi
  if [[ -f "$log_file" ]]; then cat "$log_file" >&2; fi
  return 1
}
