#!/usr/bin/env bash
set -euo pipefail

script=$(cd "$(dirname "$0")" && pwd)/remove-failed-service.sh
docker() {
    case "$2" in
        ls) echo "serviceid api replicated 0/1" ;;
        ps)
            [[ $* == *'{{.DesiredState}} {{.CurrentState}}'* ]] || exit 2
            echo "Shutdown Failed 1 minute ago | api.1 | node | error"
            if [[ $scenario == race ]]; then
                if [[ -f $marker ]]; then echo "Running Ready 1 second ago"; fi
                touch "$marker"
            elif [[ $scenario != failed ]]; then
                echo "$scenario 1 second ago | api.1 | node |"
            fi ;;
        rm) echo "removed $3" ;;
        *) exit 2 ;;
    esac
}
marker=$(mktemp -d)/seen
trap 'rm -f "$marker"; rmdir "$(dirname "$marker")"' EXIT
for scenario in "Running Failed" "Ready Rejected" "Shutdown Unknown" race \
                "Running New" "Running Allocated" "Running Pending" "Running Assigned" \
                "Running Accepted" "Running Ready" "Shutdown Starting" "Shutdown Running"; do
    if output=$(source "$script" api --apply 2>&1) || [[ $output == *removed* ]]; then
        echo "Unexpected deletion: $scenario" >&2
        exit 1
    fi
done
scenario=failed
[[ $(source "$script" api) != *removed* ]]
[[ $(source "$script" api --apply) == *"removed serviceid"* ]]
echo "remove-failed-service: passed"
