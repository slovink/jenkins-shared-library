#!/usr/bin/env bash
# ci/janitor.sh - deletes leftover Terratest resources older than MAX_AGE (plan Appendix D).
# Runs from the "terratest-janitor" Jenkins job every 6 hours. DRY_RUN=true only prints.
# Order matters: clusters -> NAT/routers -> firewalls -> subnets -> routes -> networks.
set -uo pipefail

PROJECT="${GOOGLE_CLOUD_PROJECT:?set GOOGLE_CLOUD_PROJECT}"
PREFIX="${NAME_PREFIX:-tt-}"           # must match defaults.name_prefix in test.yml
MAX_AGE="${MAX_AGE:-P6H}"              # ISO-8601 duration
DRY_RUN="${DRY_RUN:-false}"
OLD="creationTimestamp<-${MAX_AGE}"

run() { if [[ "$DRY_RUN" == "true" ]]; then echo "DRY-RUN: $*"; else "$@" || echo "WARN: failed: $*"; fi; }

echo "== GKE clusters"
gcloud container clusters list --project "$PROJECT" \
  --filter="name~^${PREFIX} AND createTime<-${MAX_AGE}" --format="value(name,location)" |
while read -r name loc; do run gcloud container clusters delete "$name" --location "$loc" --project "$PROJECT" --quiet; done

echo "== Cloud routers (NAT is deleted with its router)"
gcloud compute routers list --project "$PROJECT" --filter="name~^${PREFIX} AND ${OLD}" \
  --format="value(name,region.basename())" |
while read -r name region; do run gcloud compute routers delete "$name" --region "$region" --project "$PROJECT" --quiet; done

echo "== Firewall rules"
gcloud compute firewall-rules list --project "$PROJECT" --filter="network~/${PREFIX} AND ${OLD}" --format="value(name)" |
while read -r name; do run gcloud compute firewall-rules delete "$name" --project "$PROJECT" --quiet; done

echo "== Subnets"
gcloud compute networks subnets list --project "$PROJECT" --filter="name~^${PREFIX} AND ${OLD}" \
  --format="value(name,region.basename())" |
while read -r name region; do run gcloud compute networks subnets delete "$name" --region "$region" --project "$PROJECT" --quiet; done

echo "== Routes and networks"
gcloud compute networks list --project "$PROJECT" --filter="name~^${PREFIX} AND ${OLD}" --format="value(name)" |
while read -r net; do
  gcloud compute routes list --project "$PROJECT" --filter="network~/${net}\$ AND NOT name~^default-route" --format="value(name)" |
  while read -r r; do run gcloud compute routes delete "$r" --project "$PROJECT" --quiet; done
  run gcloud compute networks delete "$net" --project "$PROJECT" --quiet
done
echo "janitor done"
