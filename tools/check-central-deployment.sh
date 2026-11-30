#!/usr/bin/env bash
set -euo pipefail

version=${1:?A release version is required}
name="io.github.stefanlobbenmeier-copisteria-kt-$version"
token=$(printf '%s:%s' "${MAVEN_CENTRAL_USERNAME:?}" "${MAVEN_CENTRAL_PASSWORD:?}" | base64 | tr -d '\n')
central() {
    printf 'header = "Authorization: Bearer %s"\n' "$token" |
        curl --fail --silent --show-error --max-time 20 --config - "$@"
}

for attempt in {1..15}; do
    deployments=$(central 'https://central.sonatype.com/api/v1/publisher/deployments')
    id=$(jq -r --arg name "$name" '
        .. | objects | select(.deploymentName == $name) | .deploymentId // empty
    ' <<< "$deployments" | head -n 1)
    if [[ -n "$id" ]]; then
        deployment=$(central --request POST "https://central.sonatype.com/api/v1/publisher/status?id=$id")
        state=$(jq -r '.deploymentState' <<< "$deployment")
        case "$state" in
            VALIDATED|PUBLISHING|PUBLISHED)
                printf '%s %s (%s)\n' "$name" "$state" "$id"
                exit 0 ;;
            FAILED)
                jq '{deploymentId, deploymentState, errors}' <<< "$deployment" >&2
                exit 1 ;;
        esac
    fi
    sleep 4
done
echo "Timed out waiting for Central Portal validation of $name" >&2
exit 1
