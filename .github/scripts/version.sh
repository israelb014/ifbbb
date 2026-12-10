#!/usr/bin/env bash
# Computes the next semver from the last v* tag: minor if any commit since it is a feature
# (subject starts with "feat" or contains "[minor]"), major if "[major]", else patch. First release: 1.0.0.
set -euo pipefail
last=$(git tag -l 'v[0-9]*' --sort=-v:refname | head -1 || true)
if [ -z "$last" ]; then
  next="1.0.0"; range="HEAD"
else
  range="$last..HEAD"
  IFS=. read -r ma mi pa <<<"${last#v}"
  subjects=$(git log --format=%s "$range" || true)
  if grep -qiE '\[major\]' <<<"$subjects"; then next="$((ma+1)).0.0"
  elif grep -qiE '^(feat|feature)|\[minor\]' <<<"$subjects"; then next="$ma.$((mi+1)).0"
  else next="$ma.$mi.$((pa+1))"; fi
fi
notes=$(git log --format='- %s' "$range" --no-merges | grep -vE '^- (cloud: state|keepalive)' | head -40 || true)
[ -z "$notes" ] && notes="- עדכון"
echo "version=$next" >> "$GITHUB_OUTPUT"
{ echo "notes<<__EOF__"; echo "$notes"; echo "__EOF__"; } >> "$GITHUB_OUTPUT"
echo "Next version: $next (last: ${last:-none})"
