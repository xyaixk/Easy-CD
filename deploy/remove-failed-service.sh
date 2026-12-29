#!/usr/bin/env bash
set -euo pipefail

# 在 Swarm Manager 上运行。无参数列出候选，指定完整服务名预览，追加 --apply 才删除。
name=${1:-}
if (( $# > 2 )) || [[ $# -gt 0 && ! $name =~ ^[a-zA-Z0-9][a-zA-Z0-9_.-]*$ ]] ||
   [[ $# -eq 2 && $2 != --apply ]]; then
    echo "用法: bash $0 [服务名 [--apply]]" >&2
    exit 2
fi

candidates() {
    docker service ls --no-trunc --format '{{.ID}} {{.Name}} {{.Mode}} {{.Replicas}}' |
        awk '$3 ~ /^(replicated|global)$/ && $4 ~ /^0\/[1-9][0-9]*$/'
}

if [[ -z $name ]]; then
    echo "以下仅为零运行副本的候选服务，可能包含启动中的服务："
    candidates
    exit 0
fi

lookup() {
    candidates | awk -v name="$name" '"svc:" $2 == "svc:" name {print $1}'
}

id=$(lookup)
if [[ -z $id || $id == *$'\n'* ]]; then
    echo "跳过：未找到唯一匹配且副本数为 0/N (N > 0) 的服务 $name。" >&2
    exit 1
fi

check_tasks() {
    local tasks
    tasks=$(docker service ps --no-trunc --format '{{.DesiredState}} {{.CurrentState}} | {{.Name}} | {{.Node}} | {{.Error}}' "$id") || return 1
    printf '%s\n' "$tasks"
    # 只放行已明确结束、且 Swarm 不再期望运行的任务。未知状态也阻止删除。
    if ! awk '$1 !~ /^(Shutdown|Remove)$/ {active=1}
              $2 !~ /^(Failed|Rejected|Shutdown|Complete|Orphaned|Remove)$/ {active=1}
              $2 == "Failed" || $2 == "Rejected" {failed=1}
              END {exit !(failed && !active)}' <<< "$tasks"; then
        echo "跳过：缺少 Failed/Rejected 记录，或仍有任务在调度、运行或状态不明。" >&2
        return 1
    fi
}

echo "服务：$name ($id)"
check_tasks || exit 1

if [[ ${2:-} != --apply ]]; then
    echo "仅预览。确认任务失败原因后，执行：bash $0 $name --apply"
    exit 0
fi

# 按原 ID 删除，避免误删同名重建的服务。
current=$(lookup)
if [[ $current != "$id" ]]; then
    echo "服务 ID 或副本状态已变化，取消删除。" >&2
    exit 1
fi
check_tasks > /dev/null || exit 1
docker service rm "$id"
