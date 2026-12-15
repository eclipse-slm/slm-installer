#!/usr/bin/env bash
# Sets the SLM version of the installer everywhere it is named (image tags, script default, backend, frontend,
# Molecule scenarios, system tests). See RELEASE.md of eclipse-slm/slm for the version scheme.
#
# Usage: build/set-slm-version.sh <X.Y.Z | X.Y.Z-rc.N | X.Y.Z-SNAPSHOT>
#
# For a release or release candidate the script also makes slm-installer.sh download its compose file from the tag
# of the same name instead of main, so the script of a release keeps working after main has moved on.
set -euo pipefail

NEW_VERSION="${1:-}"
if [[ ! "$NEW_VERSION" =~ ^(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-SNAPSHOT|-rc\.[1-9][0-9]*)?$ ]]; then
  echo "Usage: $0 <X.Y.Z | X.Y.Z-rc.N | X.Y.Z-SNAPSHOT>" >&2
  exit 1
fi

cd "$(dirname "$0")/.."
OLD_VERSION=$(grep -oP '^SLM_VERSION=\K.+' build/.env)

if [[ "$OLD_VERSION" != "$NEW_VERSION" ]]; then
  # every tracked file that names the current version (the workflow comment is an example and stays)
  git grep -lF -- "$OLD_VERSION" -- ':!.github' | while IFS= read -r file; do
    sed -i "s/$(printf '%s' "$OLD_VERSION" | sed 's/[.]/\\./g')/$NEW_VERSION/g" "$file"
    echo "  $file"
  done
fi

if [[ "$NEW_VERSION" == *-SNAPSHOT ]]; then
  DOWNLOAD_REF=main
else
  DOWNLOAD_REF="$NEW_VERSION"
fi
sed -i -E "s/^INSTALLER_DOWNLOAD_REF=\"\\\$\{INSTALLER_DOWNLOAD_REF:-[^}]*\}\"/INSTALLER_DOWNLOAD_REF=\"\${INSTALLER_DOWNLOAD_REF:-$DOWNLOAD_REF}\"/" slm-installer.sh

LEFT=$(git grep -nF -- "$OLD_VERSION" -- ':!.github' || true)
if [[ "$OLD_VERSION" != "$NEW_VERSION" && -n "$LEFT" ]]; then
  echo "Old version $OLD_VERSION is still named in:" >&2
  echo "$LEFT" >&2
  exit 1
fi
echo "SLM version $OLD_VERSION -> $NEW_VERSION (download ref of slm-installer.sh: $DOWNLOAD_REF)"
