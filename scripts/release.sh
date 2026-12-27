#!/usr/bin/env bash
# Releases EBX Observability: tags the main branch of the remote with v<version> and pushes the tag, then creates the
# GitHub release with its notes and the release zip.
# Usage: scripts/release.sh [--yes] [--no-github]
#   --yes        do not ask before tagging (the checks still run)
#   --no-github  only tag and push; create the GitHub release by hand
# On Windows: scripts\release.cmd (runs this script with the bash of Git for Windows).
#
# What is released is main as it is on the remote (origin/main), not the branch checked out here:
#   - the version is <version> of pom.xml on origin/main (not a -SNAPSHOT), the tag is v<version>;
#   - its release notes are the "## <version>" section of docs/release-notes.md on origin/main (required);
#   - the tag must not exist yet, here or on the remote; a local main with commits not on the remote stops it;
#   - when the GitHub CLI (gh) is signed in: the last build of main must have passed, then the release is created
#     with the notes and the zip built from the tag (mvn -Prelease verify, tests skipped: the build of main ran them).
# Nothing is changed before you confirm; a tag that could not be pushed is removed again, so it can be run again.
set -u

YES=no
GITHUB=yes
for a in "$@"; do
  case "$a" in
    --yes|-y) YES=yes ;;
    --no-github) GITHUB=no ;;
    -h|--help) sed -n '2,16p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown option: $a (see --help)"; exit 2 ;;
  esac
done

fail() { echo "Release stopped: $*" >&2; exit 1; }

ROOT="$(cd "$(dirname "$0")/.." && pwd)" || exit 1
cd "$ROOT" || exit 1
command -v git >/dev/null 2>&1 || fail "git is not installed."
git rev-parse --git-dir >/dev/null 2>&1 || fail "$ROOT is not a git repository."
git remote get-url origin >/dev/null 2>&1 || fail "there is no remote named origin."

REMOTE_URL="$(git remote get-url origin)"
# owner/name of the GitHub repository, from git@github.com:owner/name.git or https://github.com/owner/name(.git)
REPO="$(printf '%s' "$REMOTE_URL" | sed -E 's#^(git@|ssh://git@|https://)([^/:]+)[/:]##; s#\.git$##')"

echo "Fetching main and the tags of $REMOTE_URL ..."
git fetch --quiet --tags origin main || fail "could not fetch from origin (network, VPN or SSH key?)."

SHA="$(git rev-parse --verify --quiet origin/main)" || fail "origin/main not found."
SUBJECT="$(git log -1 --format='%h %s (%an, %cr)' "$SHA")"

# a local main with commits that are not on the remote: those would be left out of the release
if git rev-parse --verify --quiet refs/heads/main >/dev/null; then
  AHEAD="$(git rev-list --count origin/main..main)"
  [ "$AHEAD" -gt 0 ] && fail "your local main has $AHEAD commit(s) that are not on origin/main. Push them (or merge their pull request) first, then run this again."
fi

# version: the project's own <version> of pom.xml on origin/main (the first one after </parent>)
VERSION="$(git show "$SHA:pom.xml" | awk '/<\/parent>/ {p=1; next} p && /<version>/ {gsub(/.*<version>|<\/version>.*/, ""); print; exit}' | tr -d '[:space:]')"
[ -n "$VERSION" ] || fail "no <version> found in pom.xml on origin/main."
case "$VERSION" in *SNAPSHOT*) fail "pom.xml on origin/main says $VERSION: set the release version (without -SNAPSHOT) first." ;; esac
TAG="v$VERSION"

git rev-parse --verify --quiet "refs/tags/$TAG" >/dev/null && fail "tag $TAG already exists here ($(git rev-parse --short "$TAG^{commit}")). Raise <version> in pom.xml for a new release."
[ -n "$(git ls-remote --tags origin "refs/tags/$TAG")" ] && fail "tag $TAG already exists on origin."

# release notes: the "## <version>" section of docs/release-notes.md, up to the next ## or # title
NOTES_FILE="$(mktemp)"
TAG_FILE="$(mktemp)"
WORKTREE=""
cleanup() {
  rm -f "$NOTES_FILE" "$TAG_FILE"
  if [ -n "$WORKTREE" ]; then git worktree remove --force "$WORKTREE" >/dev/null 2>&1; rm -rf "$WORKTREE"; fi
}
trap cleanup EXIT
git show "$SHA:docs/release-notes.md" | awk -v v="## $VERSION" '
  $0 == v {on=1; next}
  on && (/^## / || /^# /) {exit}
  on {line[++n] = $0}
  END {while (n > 0 && line[n] ~ /^[[:space:]]*$/) n--; for (i = 1; i <= n; i++) print line[i]}' | sed -e '/./,$!d' > "$NOTES_FILE"
[ -s "$NOTES_FILE" ] || fail "docs/release-notes.md on origin/main has no \"## $VERSION\" section: write the release notes first."

# the last build of main (GitHub Actions), when the GitHub CLI can tell
GH=no
if [ "$GITHUB" = yes ] && command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
  GH=yes
  BUILD="$(gh run list --repo "$REPO" --branch main --workflow build.yml --limit 1 --json headSha,status,conclusion \
    --jq '.[0] | "\(.headSha) \(.status) \(.conclusion)"' 2>/dev/null)"
  set -- $BUILD
  if [ "${1:-}" != "$SHA" ]; then
    echo "Warning: no build of this commit of main was found on GitHub Actions."
  elif [ "${2:-}" != completed ]; then
    echo "Warning: the build of this commit of main has not finished yet (${2:-unknown})."
  elif [ "${3:-}" != success ]; then
    fail "the build of this commit of main did not pass (${3:-unknown}): see https://github.com/$REPO/actions"
  fi
fi

echo
echo "  Release      EBX Observability $VERSION"
echo "  Tag          $TAG"
echo "  Commit       $SUBJECT  (origin/main)"
echo "  Remote       $REMOTE_URL"
if [ "$GH" = yes ]; then
  echo "  GitHub       release with these notes and ebx-data-observability-$VERSION.zip"
elif [ "$GITHUB" = yes ]; then
  echo "  GitHub       no signed-in GitHub CLI (gh): the release page is created by hand afterwards"
fi
echo "  Notes        $(wc -l < "$NOTES_FILE" | tr -d ' ') lines from docs/release-notes.md, starting:"
head -5 "$NOTES_FILE" | cut -c1-110 | sed 's/^/                 /'
echo
if [ "$YES" != yes ]; then
  printf 'Tag origin/main as %s and push it? [y/N] ' "$TAG"
  read -r answer
  case "$answer" in y|Y|yes|YES) ;; *) echo "Nothing was changed."; exit 0 ;; esac
fi

{ echo "EBX Observability $VERSION"; echo; cat "$NOTES_FILE"; } > "$TAG_FILE"
git tag -a "$TAG" -F "$TAG_FILE" --cleanup=verbatim "$SHA" || fail "could not create the tag."
if ! git push origin "refs/tags/$TAG"; then
  git tag -d "$TAG" >/dev/null
  fail "could not push $TAG to origin (rights on the repository, branch protection or network); the local tag was removed again."
fi
echo "Pushed $TAG ($(git rev-parse --short "$SHA"))."

if [ "$GH" != yes ]; then
  echo
  echo "Create the release page: https://github.com/$REPO/releases/new?tag=$TAG"
  echo "  title: EBX Observability $VERSION; notes: the \"## $VERSION\" section of docs/release-notes.md;"
  echo "  attach target/ebx-data-observability-$VERSION.zip, built with mvn clean verify -Prelease from the tag."
  exit 0
fi

# the release zip, built from the tag itself in a temporary folder (the working copy here is not touched)
ZIP=""
if command -v mvn >/dev/null 2>&1; then
  WORKTREE="$(mktemp -d)/ebx-data-observability-$VERSION"
  echo "Building the release zip from $TAG ..."
  if git worktree add --quiet --detach "$WORKTREE" "$TAG" && (cd "$WORKTREE" && mvn -q -B -DskipTests -DskipITs -Prelease verify); then
    ZIP="$WORKTREE/target/ebx-data-observability-$VERSION.zip"
    [ -f "$ZIP" ] || { echo "Warning: the build made no $(basename "$ZIP")."; ZIP=""; }
  else
    echo "Warning: the release zip could not be built; the release is created without it."
  fi
else
  echo "Warning: Maven (mvn) is not on the PATH: the release is created without the zip."
fi

if gh release create "$TAG" --repo "$REPO" --verify-tag --title "EBX Observability $VERSION" --notes-file "$NOTES_FILE" ${ZIP:+"$ZIP"}; then
  echo "Release: https://github.com/$REPO/releases/tag/$TAG"
  [ -n "$ZIP" ] || echo "Attach the zip by hand: https://github.com/$REPO/releases/edit/$TAG"
else
  echo "The tag is pushed, but the GitHub release could not be created: https://github.com/$REPO/releases/new?tag=$TAG"
  exit 1
fi
